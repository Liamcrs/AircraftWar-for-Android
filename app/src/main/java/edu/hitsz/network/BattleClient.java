package edu.hitsz.network;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** No Android references: callbacks are delivered through the supplied UI executor. */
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

    public synchronized void connect(String host, int port, String difficulty) {
        if (connected || closed.get()) throw new IllegalStateException("Client already used");
        connected = true;
        new Thread(() -> readLoop(host, port, difficulty), "Battle-receive").start();
    }
    public void identify(String player) { identity=player; }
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
            sender.scheduleAtFixedRate(new Runnable() {
                int ticks;
                @Override public void run() {
                    try {
                        synchronized(BattleClient.this) {
                            String command;
                            while((command=commands.poll())!=null) write(output,command);
                            String update = latestUpdate.getAndSet(null);
                            if (readyRequested.getAndSet(false)) write(output, "READY");
                            if (update != null) write(output, update);
                        }
                        if (ticks++ % 20 == 0) write(output, "PING");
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
            return;
        }
        if (line.startsWith("RESULT\t") && started) {
            String[] fields = BattleProtocol.fields(line, "RESULT", 4);
            State state = new State(BattleProtocol.number(fields[1]), BattleProtocol.number(fields[2]), true, true);
            int winner = BattleProtocol.number(fields[3]);
            int expected = state.firstScore == state.secondScore ? 0 : state.firstScore > state.secondScore ? 1 : 2;
            if (winner != expected) throw new IOException("Invalid result");
            terminal = true;
            emit(listener -> listener.onResult(state, winner));
            return;
        }
        if (line.equals("LEFT")) { fail(true); return; }
        throw new IOException("Unexpected server frame");
    }

    private static void write(BufferedWriter output, String line) throws IOException {
        output.write(line); output.write('\n'); output.flush();
    }

    private void emit(Consumer<Listener> callback) {
        ui.execute(() -> {
            Listener target = listener;
            if (target != null) callback.accept(target);
        });
    }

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

    @Override public void close() {
        listener = null;
        closed.set(true);
        stopTransport();
    }
}
