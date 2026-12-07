package edu.hitsz.server;

import edu.hitsz.network.BattleProtocol;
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

    public BattleServer(String host, int port) throws IOException {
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
                String[] fields = BattleProtocol.fields(hello, "JOIN", 2);
                if (!BattleProtocol.validDifficulty(fields[1])) throw new IOException("Invalid difficulty");
                socket.setSoTimeout(15000);
                join(this, fields[1]);
                String line;
                while (!closed.get() && (line = BattleProtocol.readLine(input)) != null) {
                    if (line.equals("PING")) { send("PONG", false); continue; }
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
        boolean finished;

        Room(Peer first, Peer second) { players = new Peer[] {first, second}; }
        synchronized void start() {
            if (finished) return;
            players[0].send("START\t1", false);
            players[1].send("START\t2", false);
            broadcastState();
        }

        synchronized void update(Peer peer, int score, boolean isDead) throws IOException {
            if (finished) return;
            int index = peer == players[0] ? 0 : 1;
            if (score < scores[index] || (dead[index] && (score != scores[index] || !isDead)))
                throw new IOException("Invalid round transition");
            if (score == scores[index] && isDead == dead[index]) return;
            scores[index] = score;
            dead[index] = isDead;
            broadcastState();
            if (dead[0] && dead[1]) {
                finished = true;
                int winner = scores[0] == scores[1] ? 0 : scores[0] > scores[1] ? 1 : 2;
                String result = "RESULT\t" + scores[0] + "\t" + scores[1] + "\t" + winner;
                for (Peer player : players) player.send(result, true);
            }
        }

        private void broadcastState() {
            String state = "STATE\t" + scores[0] + "\t" + scores[1] + "\t"
                    + (dead[0] ? 1 : 0) + "\t" + (dead[1] ? 1 : 0);
            for (Peer player : players) player.send(state, false);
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
    }

    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : BattleProtocol.DEFAULT_PORT;
        String host = args.length > 1 ? args[1] : "0.0.0.0";
        try (BattleServer server = new BattleServer(host, port)) {
            Runtime.getRuntime().addShutdownHook(new Thread(server::close));
            server.serve();
        }
    }
}
