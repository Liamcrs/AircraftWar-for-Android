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

    public void serve() throws IOException {
        System.out.println("Battle server listening on " + listener.getLocalSocketAddress());
        while (!closed) {
            Socket socket;
            try { socket = listener.accept(); }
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

    private void join(Peer peer, String difficulty) {
        Room matched;
        synchronized (this) {
            if (closed || peer.closed.get()) return;
            Peer other = waiting.remove(difficulty);
            if (other == null || other.closed.get()) {
                waiting.put(difficulty, peer);
                peer.send("WAIT", false);
                return;
            }
            matched = new Room(other, peer);
            other.room = matched;
            peer.room = matched;
        }
        matched.start();
    }

    private void leave(Peer peer) {
        synchronized (this) { waiting.values().removeIf(value -> value == peer); }
        if (peer.room != null) peer.room.left(peer);
    }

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

        synchronized void ready(Peer peer) {
            if (finished || started) return;
            ready[peer == players[0] ? 0 : 1] = true;
            broadcastReady();
            if (ready[0] && ready[1]) {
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
        private void settle() {
            if (!finished && dead[0] && dead[1] && !pending[0] && !pending[1]) {
                finished = true;
                int winner = scores[0] == scores[1] ? 0 : scores[0] > scores[1] ? 1 : 2;
                String result = "RESULT\t" + scores[0] + "\t" + scores[1] + "\t" + winner;
                for (Peer player : players) player.send(result, true);
            }
        }
        synchronized void hold(Peer peer,int score) throws IOException {
            if(finished) return;
            int index=peer==players[0]?0:1;
            if(!started || revived[index] || dead[index] || score<scores[index]) throw new IOException("Invalid revive offer");
            if(pending[index]) return;
            scores[index]=score; pending[index]=true;
            broadcastState();
            deadlines.schedule(() -> expire(index),180,TimeUnit.SECONDS);
        }
        private synchronized void expire(int index) {
            if(finished || !pending[index]) return;
            pending[index]=false; dead[index]=true;
            players[index].send("EXPIRED",false); broadcastState(); settle();
        }
        synchronized void giveUp(Peer peer) {
            if(finished) return;
            int index=peer==players[0]?0:1;
            if(!pending[index]) return;
            pending[index]=false; dead[index]=true; broadcastState(); settle();
        }
        synchronized void revive(Peer peer,String token) {
            if(finished) return;
            int index=peer==players[0]?0:1;
            if(revived[index] && reviveToken[index].equals(token)) { peer.send("REVIVED",false); return; }
            if(!pending[index] || revived[index] || rewards==null) { peer.send("REVIVE_DENIED",false); return; }
            try {
                if(!rewards.consumeRevive(peer.playerId,roundId,token)) { peer.send("REVIVE_DENIED",false); return; }
            } catch(RuntimeException failure) { peer.send("REVIVE_DENIED",false); return; }
            revived[index]=true; reviveToken[index]=token; pending[index]=false; dead[index]=false;
            peer.send("REVIVED",false); broadcastState();
        }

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
            server.serve();
        }
    }
}
