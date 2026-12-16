package edu.hitsz.server;

import edu.hitsz.network.BattleProtocol;
import edu.hitsz.server.shop.ShopStore;
import edu.hitsz.server.shop.ShopHttpServer;
import java.nio.file.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Independent Java server: matches equal difficulties, relays scores and decides results. */
// 先读 main→serve→Peer.run→join→Room。
// 只管理配对、比分与状态，敌机和碰撞在客户端计算；状态校验不等于完整反作弊。
public final class BattleServer implements AutoCloseable {
    private final ServerSocket listener;
    private final Set<Peer> peers = ConcurrentHashMap.newKeySet();
    private final Map<String, Peer> waiting = new HashMap<>();
    private final ThreadPoolExecutor readers = new ThreadPoolExecutor(0, 32, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), runnable -> new Thread(runnable, "battle-reader"));
    private volatile boolean closed;
    private final ShopStore rewards;
    private final ScheduledExecutorService deadlines=Executors.newSingleThreadScheduledExecutor();

    public BattleServer(String host, int port) throws IOException {
        this(host,port,null);
    }
    public BattleServer(String host,int port,ShopStore rewards) throws IOException {
        this.rewards=rewards;
        listener = new ServerSocket();
        listener.setReuseAddress(true);
        listener.bind(new InetSocketAddress(host, port));
    }

    public int port() { return listener.getLocalPort(); }

    // accept 等待新连接；每个连接交给 Peer 与工作线程，主接收循环继续接待其他玩家。
    public void serve() throws IOException {
        System.out.println("Battle server listening on " + listener.getLocalSocketAddress());
        while (!closed) {
            Socket socket;
            try { socket = listener.accept(); }
            // ServerSocket 在电脑监听，accept 返回的是一名玩家的 Socket；它不负责计算 Android 游戏画面。
            catch (SocketException failure) { if (closed) break; throw failure; }
            Peer peer = null;
            try {
                socket.setTcpNoDelay(true);
                socket.setSoTimeout(5000);
                peer = new Peer(socket);
                peers.add(peer);
                readers.execute(peer);
            } catch (IOException | RejectedExecutionException failure) {
                if (peer != null) peer.close(); else socket.close();
            }
        }
    }

    // 按难度从 waiting 找搭档：无人则等待，有人则创建 Room；保护共享表避免同时匹配冲突。
    private void join(Peer peer, String difficulty) {
        Room matched;
        synchronized (this) {
            if (closed || peer.closed.get()) return;
            Peer other = waiting.remove(difficulty);
            // waiting 以 EASY/NORMAL/HARD 为键，难度不同会处在不同等待项中，因此不会互相配对。
            if (other == null || other.closed.get()) {
                waiting.put(difficulty, peer);
                peer.send("WAIT", false);
                return;
            }
            matched = new Room(other, peer);
            // 已有等待者成为 players[0]，新加入者成为 players[1]；Room.start 据此发送玩家编号 1/2。
            other.room = matched;
            peer.room = matched;
        }
        // 先释放服务器匹配锁再进入 Room 锁，避免与断线清理形成相反加锁顺序。
        matched.start();
    }

    private void leave(Peer peer) {
        synchronized (this) { waiting.values().removeIf(value -> value == peer); }
        if (peer.room != null) peer.room.left(peer);
    }

    // 一个 Peer 代表一条客户端连接；读取线程解析命令，独立写线程消费有界发送队列。
    // Room 广播只入队，慢客户端不会让正常发送一直阻塞在房间锁内。
    private final class Peer implements Runnable, AutoCloseable {
        final Socket socket;
        final BufferedReader input;
        final BufferedWriter output;
        final BlockingQueue<Frame> outgoing = new ArrayBlockingQueue<>(128);
        final AtomicBoolean closed = new AtomicBoolean();
        volatile Room room;
        String playerId;
        Thread writer;

        Peer(Socket socket) throws IOException {
            this.socket = socket;
            input = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            output = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
        }

        @Override public void run() {
            writer = new Thread(this::writeLoop, "battle-writer");
            writer.start();
            try {
                // 先验证 JOIN 与难度，再加入匹配；可选玩家 UUID 用于把 Socket 对局关联到 HTTP 账户。
                String hello = BattleProtocol.readLine(input);
                if (hello == null) return;
                String[] fields = hello.split("\t",-1);
                if((fields.length!=2 && fields.length!=3) || !fields[0].equals("JOIN")) throw new IOException("Invalid JOIN");
                playerId=fields.length==3?fields[2]:"";
                if(fields.length==3 && !playerId.matches("[a-zA-Z0-9-]{16,64}")) throw new IOException("Invalid player ID");
                if (!BattleProtocol.validDifficulty(fields[1])) throw new IOException("Invalid difficulty");
                socket.setSoTimeout(15000);
                join(this, fields[1]);
                String line;
                while (!closed.get() && (line = BattleProtocol.readLine(input)) != null) {
                    if (line.equals("PING")) { send("PONG", false); continue; }
                    if(line.startsWith("HOLD\t")) {
                        if(room==null) throw new IOException("Not matched");
                        room.hold(this,BattleProtocol.number(BattleProtocol.fields(line,"HOLD",2)[1])); continue;
                    }
                    if(line.equals("GIVEUP")) {
                        if(room==null) throw new IOException("Not matched");
                        room.giveUp(this); continue;
                    }
                    if(line.startsWith("REVIVE\t")) {
                        if(room==null) throw new IOException("Not matched");
                        room.revive(this,BattleProtocol.fields(line,"REVIVE",2)[1]); continue;
                    }
                    if (line.equals("READY")) {
                        if (room == null) throw new IOException("Not matched");
                        room.ready(this);
                        continue;
                    }
                    String[] update = BattleProtocol.fields(line, "UPDATE", 3);
                    Room current = room;
                    if (current == null) throw new IOException("Not matched");
                    current.update(this, BattleProtocol.number(update[1]), BattleProtocol.dead(update[2]));
                }
            } catch (IOException failure) {
                if (!closed.get()) System.out.println("Connection ended: " + failure.getMessage());
            } finally { close(); }
        }

        void send(String message, boolean terminal) {
            if (!closed.get() && !outgoing.offer(new Frame(message, terminal))) close();
        }

        private void writeLoop() {
            try {
                while (!closed.get()) {
                    Frame frame = outgoing.take();
                    output.write(frame.message);
                    output.write('\n');
                    output.flush();
                    if (frame.terminal) break;
                }
            } catch (IOException failure) {
                // Closing the socket also wakes its reader.
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
            } finally { close(); }
        }

        @Override public void close() {
            if (!closed.compareAndSet(false, true)) return;
            try { socket.close(); } catch (IOException ignored) { }
            if (writer != null) writer.interrupt();
            peers.remove(this);
            leave(this);
        }
    }

    private static final class Frame {
        final String message;
        final boolean terminal;
        Frame(String message, boolean terminal) { this.message = message; this.terminal = terminal; }
    }

    // 数组下标 0/1 对应协议玩家 1/2；roundId 是本局 UUID。
    // 双方接收线程会同时访问同一房间，状态入口用 synchronized 串行修改。
    private final class Room {
        final Peer[] players;
        final int[] scores = {0, 0};
        final boolean[] dead = {false, false};
        final boolean[] ready = {false, false};
        final boolean[] pending={false,false},revived={false,false};
        final String roundId=UUID.randomUUID().toString();
        final String[] reviveToken={"",""};
        boolean finished, started;

        Room(Peer first, Peer second) { players = new Peer[] {first, second}; }
        synchronized void start() {
            if (finished) return;
            players[0].send("MATCH\t1", false);
            players[1].send("MATCH\t2", false);
            broadcastReady();
        }

        // 两人都 ready 才发 ROUND 和 START：先让客户端知道本局编号，再允许创建游戏。
        synchronized void ready(Peer peer) {
            if (finished || started) return;
            ready[peer == players[0] ? 0 : 1] = true;
            broadcastReady();
            if (ready[0] && ready[1]) {
            // 服务端在这里决定开局；只有一个 true 时仅广播准备状态，两人都 true 才发送 ROUND 和 START。
                started = true;
                for(Peer player:players) player.send("ROUND\t"+roundId,false);
                players[0].send("START\t1", false);
                players[1].send("START\t2", false);
                broadcastState();
            }
        }

        private void broadcastReady() {
            String message = "READY\t" + (ready[0] ? 1 : 0) + "\t" + (ready[1] ? 1 : 0);
            for (Peer player : players) player.send(message, false);
        }

        // 检查已开局、分数不倒退和死亡状态不非法逆转，再广播并尝试结算。
        synchronized void update(Peer peer, int score, boolean isDead) throws IOException {
            if (finished) return;
            if (!started) throw new IOException("Players are not ready");
            int index = peer == players[0] ? 0 : 1;
            if (score < scores[index] || (dead[index] && (score != scores[index] || !isDead))
                    || (pending[index] && (!isDead || score!=scores[index])))
                throw new IOException("Invalid round transition");
            if (score == scores[index] && isDead == dead[index] && !pending[index]) return;
            scores[index] = score;
            dead[index] = isDead;
            pending[index]=false;
            broadcastState();
            settle();
        }
        // 只有双方最终死亡且没有等待复活，才比较分数并广播同一结果。
        // winner=0 为平局，1/2 为对应玩家；terminal 帧由写线程发送后关闭连接。
        private void settle() {
            if (!finished && dead[0] && dead[1] && !pending[0] && !pending[1]) {
                finished = true;
                int winner = scores[0] == scores[1] ? 0 : scores[0] > scores[1] ? 1 : 2;
                // 得分相等 winner=0，否则为分数较高者的编号；同一条 RESULT 发给双方，避免各自结算产生不同结果。
                String result = "RESULT\t" + scores[0] + "\t" + scores[1] + "\t" + winner;
                for (Peer player : players) player.send(result, true);
            }
        }
        // 首次死亡先冻结本方分数并标记 pending，不立即标为最终死亡。
        // 180 秒未完成则 expire，避免对手无限等待。
        synchronized void hold(Peer peer,int score) throws IOException {
            if(finished) return;
            int index=peer==players[0]?0:1;
            if(!started || revived[index] || dead[index] || score<scores[index]) throw new IOException("Invalid revive offer");
            if(pending[index]) return;
            scores[index]=score; pending[index]=true;
            broadcastState();
            deadlines.schedule(() -> expire(index),180,TimeUnit.SECONDS);
            // 180 秒只限制复活等待；超时转为最终死亡，对手无需无限等待，但不会暂停对手的本地游戏。
        }
        private synchronized void expire(int index) {
            if(finished || !pending[index]) return;
            pending[index]=false; dead[index]=true;
            players[index].send("EXPIRED",false); broadcastState(); settle();
        }
        // 放弃把 pending 转成最终死亡，再检查是否满足双方结算条件。
        synchronized void giveUp(Peer peer) {
            if(finished) return;
            int index=peer==players[0]?0:1;
            if(!pending[index]) return;
            pending[index]=false; dead[index]=true; broadcastState(); settle();
        }
        // 复活须处于 pending 且本局未复活；消费绑定本人、本局的已完成广告凭证。
        // 同一成功 token 再来只重发确认，避免一次响应丢失导致重复消耗。
        synchronized void revive(Peer peer,String token) {
            if(finished) return;
            int index=peer==players[0]?0:1;
            if(revived[index] && reviveToken[index].equals(token)) { peer.send("REVIVED",false); return; }
            if(!pending[index] || revived[index] || rewards==null) { peer.send("REVIVE_DENIED",false); return; }
            try {
                if(!rewards.consumeRevive(peer.playerId,roundId,token)) { peer.send("REVIVE_DENIED",false); return; }
                // 仅等待状态还不够：必须验证当前玩家、本场 roundId 和已完成且未消费的复活 token。
            } catch(RuntimeException failure) { peer.send("REVIVE_DENIED",false); return; }
            revived[index]=true; reviveToken[index]=token; pending[index]=false; dead[index]=false;
            peer.send("REVIVED",false); broadcastState();
        }

        // STATE 发送双方分数/最终死亡；PENDING 另发双方复活等待状态，界面不能只看 dead。
        private void broadcastState() {
            String state = "STATE\t" + scores[0] + "\t" + scores[1] + "\t"
                    + (dead[0] ? 1 : 0) + "\t" + (dead[1] ? 1 : 0);
            for (Peer player : players) player.send(state, false);
            for (Peer player : players) player.send("PENDING\t"+(pending[0]?1:0)+"\t"+(pending[1]?1:0),false);
        }

        synchronized void left(Peer peer) {
            if (finished) return;
            finished = true;
            for (Peer player : players) if (player != peer) player.send("LEFT", true);
        }
    }

    @Override public void close() {
        closed = true;
        try { listener.close(); } catch (IOException ignored) { }
        for (Peer peer : new ArrayList<>(peers)) peer.close();
        readers.shutdownNow();
        deadlines.shutdownNow();
    }

    // 参数依次为 Socket端口、监听地址、HTTP端口、SQLite路径。
    // HTTP 与 Socket 服务共享同一 ShopStore，联机复活才能查询并消费广告任务。
    // 默认 data/shop.db 按进程工作目录解析；try-with-resources 在退出时关闭服务和数据库。
    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : BattleProtocol.DEFAULT_PORT;
        String host = args.length > 1 ? args[1] : "0.0.0.0";
        int httpPort = args.length > 2 ? Integer.parseInt(args[2]) : 8080;
        Path db = Paths.get(args.length > 3 ? args[3] : "data/shop.db").toAbsolutePath();
        Files.createDirectories(db.getParent());
        try (ShopStore store = new ShopStore(db);
             ShopHttpServer shop = new ShopHttpServer(host, httpPort, store);
             BattleServer server = new BattleServer(host, port,store)) {
            Runtime.getRuntime().addShutdownHook(new Thread(server::close));
            shop.start();
            // HTTP 服务默认 8080，负责商城 JSON 和视频；下一句 serve 启动 Socket 接收循环，默认 8888 管对战。
            // 两项服务共享 store，所以 HTTP 完成的复活广告可由 Socket 房间查询并消费。
            server.serve();
        }
    }
}
