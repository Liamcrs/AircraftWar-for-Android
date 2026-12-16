package edu.hitsz.network;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** No Android references: callbacks are delivered through the supplied UI executor. */
// 连接→readLoop，接收→receive，通知页面→emit。
// 本类不直接依赖 Android；Activity 注入主线程执行器，实现网络与界面分离。
public final class BattleClient implements AutoCloseable {
    public interface Listener {
        void onWaiting();
        default void onMatched(int player) { }
        default void onReady(boolean first, boolean second) { }
        default void onRound(String round) { }
        default void onPending(boolean first,boolean second) { }
        default void onRevived(boolean allowed) { }
        default void onReviveExpired() { }
        void onStart(int player);
        void onState(State state);
        void onResult(State state, int winner);
        void onDisconnected(boolean peerLeft);
    }

    public static final class State {
        public final int firstScore, secondScore;
        public final boolean firstDead, secondDead;
        public State(int firstScore, int secondScore, boolean firstDead, boolean secondDead) {
            this.firstScore = firstScore; this.secondScore = secondScore;
            this.firstDead = firstDead; this.secondDead = secondDead;
        }
    }

    private final Executor ui;
    private volatile Listener listener;
    private final AtomicBoolean closed = new AtomicBoolean();
    // 比分是可覆盖的最新状态：100→120→150 可只发 150；操作命令则放入 commands 排队。
    private final AtomicReference<String> latestUpdate = new AtomicReference<>();
    private final AtomicBoolean readyRequested = new AtomicBoolean();
    private final BlockingQueue<String> commands=new LinkedBlockingQueue<>();
    private String identity="";
    private final ScheduledExecutorService sender = Executors.newSingleThreadScheduledExecutor(
            runnable -> new Thread(runnable, "Battle-send"));
    private volatile Socket socket;
    private volatile boolean started;
    private boolean connected, terminal;

    public BattleClient(Executor ui, Listener listener) { this.ui = ui; this.listener = listener; }

    // 连接和阻塞读取在 Battle-receive 子线程中进行，防止阻塞 Android 主线程。
    public synchronized void connect(String host, int port, String difficulty) {
        if (connected || closed.get()) throw new IllegalStateException("Client already used");
        connected = true;
        new Thread(() -> readLoop(host, port, difficulty), "Battle-receive").start();
    }
    public void identify(String player) { identity=player; }
    // 清除旧 UPDATE，再入队 HOLD；与发送端共用锁，保证先后关系。
    // 否则旧存活/死亡更新可能在 HOLD 后发送，破坏服务端的等待复活状态。
    public synchronized void hold(int score) { latestUpdate.set(null); commands.offer("HOLD\t"+score); }
    public void giveUp() { commands.offer("GIVEUP"); }
    public void revive(String token) { commands.offer("REVIVE\t"+token); }

    /** Coalesces frequent game events; at most one latest state is sent per 100 ms. */
    public void update(int score, boolean dead) {
        if (started && !closed.get()) latestUpdate.set(BattleProtocol.update(score, dead));
    }
    public void ready() { if (!closed.get()) readyRequested.set(true); }

    private void readLoop(String host, int port, String difficulty) {
        Socket connection = new Socket();
        socket = connection;
        try {
            if (closed.get()) return;
            connection.connect(new InetSocketAddress(host, port), 5000);
            connection.setSoTimeout(15000);
            connection.setTcpNoDelay(true);
            BufferedWriter output = new BufferedWriter(new OutputStreamWriter(connection.getOutputStream(), StandardCharsets.UTF_8));
            BufferedReader input = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8));
            write(output, "JOIN\t" + difficulty+(identity.isEmpty()?"":"\t"+identity));
            // 第一条业务消息携带难度及可选 UUID；服务端 Peer.run 读取它后调用 join，决定等待或匹配。
            // 发送线程每 100ms 取最新比分并发送排队操作；每 20 次调度发 PING，约每 2 秒一次。
            // 读取与发送各自等待，主线程仅提交状态；Socket 读超时用于发现长期无响应。
            sender.scheduleAtFixedRate(new Runnable() {
                int ticks;
                @Override public void run() {
                    try {
                        synchronized(BattleClient.this) {
                            String command;
                            while((command=commands.poll())!=null) write(output,command);
                            String update = latestUpdate.getAndSet(null);
                            // 原子取出并清空最新状态；两次发送之间从 100→120→150，只需发送 150，不积压过时比分。
                            if (readyRequested.getAndSet(false)) write(output, "READY");
                            if (update != null) write(output, update);
                        }
                        if (ticks++ % 20 == 0) write(output, "PING");
                        // 即使没有新比分也发送心跳；接收端 15 秒读超时是发现失联的机制，不是游戏时长限制。
                    } catch (IOException failure) { fail(false); }
                }
            }, 0, 100, TimeUnit.MILLISECONDS);
            String line;
            while (!closed.get() && (line = BattleProtocol.readLine(input)) != null) {
                receive(line);
                if (terminal) return;
            }
        } catch (IOException | RuntimeException failure) {
            // Refused connection, timeouts and malformed server frames share a recoverable UI path.
            System.err.println("Battle connection ended: " + failure.getClass().getSimpleName() + ": " + failure.getMessage());
        } finally {
            if (!closed.get() && !terminal) fail(false);
            try { connection.close(); } catch (IOException ignored) { }
            sender.shutdownNow();
        }
    }

    // 按消息类型分派 Listener 回调：先读 WAIT/MATCH/READY/START，再读 STATE/RESULT。
    // RESULT 标记正常终局；连接随后关闭时，不应再次报告为意外断线。
    private void receive(String line) throws IOException {
        if (line.equals("PONG")) return;
        if(line.startsWith("ROUND\t")) { String round=BattleProtocol.fields(line,"ROUND",2)[1]; emit(listener->listener.onRound(round)); return; }
        if(line.startsWith("PENDING\t")) {
            String[] values=BattleProtocol.fields(line,"PENDING",3);
            boolean first=BattleProtocol.dead(values[1]),second=BattleProtocol.dead(values[2]);
            emit(listener->listener.onPending(first,second)); return;
        }
        if(line.equals("REVIVED") || line.equals("REVIVE_DENIED")) { emit(listener->listener.onRevived(line.equals("REVIVED"))); return; }
        if(line.equals("EXPIRED")) { emit(Listener::onReviveExpired); return; }
        if (line.equals("WAIT") && !started) { emit(Listener::onWaiting); return; }
        if (line.startsWith("MATCH\t") && !started) {
            int player = BattleProtocol.number(BattleProtocol.fields(line,"MATCH",2)[1]);
            if (player != 1 && player != 2) throw new IOException("Invalid player");
            emit(listener -> listener.onMatched(player));
            return;
        }
        if (line.startsWith("READY\t") && !started) {
            String[] fields = BattleProtocol.fields(line,"READY",3);
            boolean first = BattleProtocol.dead(fields[1]), second = BattleProtocol.dead(fields[2]);
            emit(listener -> listener.onReady(first,second));
            return;
        }
        if (line.startsWith("START\t") && !started) {
            String[] fields = BattleProtocol.fields(line, "START", 2);
            int player = BattleProtocol.number(fields[1]);
            if (player != 1 && player != 2) throw new IOException("Invalid player");
            started = true;
            emit(listener -> listener.onStart(player));
            return;
        }
        if (line.startsWith("STATE\t") && started) {
            String[] fields = BattleProtocol.fields(line, "STATE", 5);
            State state = new State(BattleProtocol.number(fields[1]), BattleProtocol.number(fields[2]),
                    BattleProtocol.dead(fields[3]), BattleProtocol.dead(fields[4]));
            emit(listener -> listener.onState(state));
            // 比分解析完成后经 emit 回到主线程，触发 OnlineBattleActivity.onState，再由 renderState 更新文字。
            return;
        }
        if (line.startsWith("RESULT\t") && started) {
            String[] fields = BattleProtocol.fields(line, "RESULT", 4);
            State state = new State(BattleProtocol.number(fields[1]), BattleProtocol.number(fields[2]), true, true);
            int winner = BattleProtocol.number(fields[3]);
            int expected = state.firstScore == state.secondScore ? 0 : state.firstScore > state.secondScore ? 1 : 2;
            if (winner != expected) throw new IOException("Invalid result");
            terminal = true;
            // 标记正常结算已经到达；随后服务器关闭 Socket，不应再被 finally 当作意外断线通知页面。
            emit(listener -> listener.onResult(state, winner));
            return;
        }
        if (line.equals("LEFT")) { fail(true); return; }
        throw new IOException("Unexpected server frame");
    }

    private static void write(BufferedWriter output, String line) throws IOException {
        output.write(line); output.write('\n'); output.flush();
    }

    // 这里使用构造时注入的 ui 执行器；Android 页面传入 main.post，界面回调就在主线程。
    private void emit(Consumer<Listener> callback) {
        ui.execute(() -> {
            Listener target = listener;
            if (target != null) callback.accept(target);
        });
    }

    // 多个线程都可能发现断线，compareAndSet 只允许首次发现者通知页面并清理连接。
    private void fail(boolean peerLeft) {
        if (closed.compareAndSet(false, true)) {
            emit(target -> target.onDisconnected(peerLeft));
            stopTransport();
        }
    }

    private void stopTransport() {
        sender.shutdownNow();
        Socket current = socket;
        if (current != null) try { current.close(); } catch (IOException ignored) { }
    }

    // 页面主动退出先解除 listener，再关闭 Socket 与发送线程，避免旧回调继续操作页面。
    @Override public void close() {
        listener = null;
        closed.set(true);
        stopTransport();
    }
}
