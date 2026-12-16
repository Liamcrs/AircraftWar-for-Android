package edu.hitsz.server;

import edu.hitsz.network.BattleProtocol;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;

/** Real loopback TCP tests, independent of Android and third-party test libraries. */
public final class BattleServerChecks {
    private static int passed;
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        passed++;
    }

    private static final class Client implements AutoCloseable {
        final Socket socket;
        final BufferedReader input;
        final BufferedWriter output;
        Client(int port, String difficulty) throws IOException {
            socket = new Socket("127.0.0.1", port);
            socket.setSoTimeout(2000);
            input = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            output = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
            send("JOIN\t" + difficulty);
        }
        void send(String frame) throws IOException { output.write(frame + "\n"); output.flush(); }
        String read() throws IOException {
            String line;
            do { line=BattleProtocol.readLine(input); }
            while(line!=null && (line.startsWith("ROUND\t") || line.startsWith("PENDING\t")));
            return line;
        }
        String until(String type) throws IOException {
            for (int i = 0; i < 30; i++) {
                String line = read();
                if (line == null) throw new AssertionError("EOF waiting for " + type);
                if(line.startsWith("MATCH\t")) send("READY");
                if (line.equals(type) || line.startsWith(type + "\t")) return line;
            }
            throw new AssertionError("Missing " + type);
        }
        @Override public void close() throws IOException { socket.close(); }
    }

    public static void main(String[] args) throws Exception {
    // 这里用真实 Socket 模拟玩家，检查按难度匹配、双方准备、比分广播、最终结果和断线处理；断言失败会抛出异常。
        try (BattleServer server = new BattleServer("127.0.0.1", 0)) {
            Thread thread = new Thread(() -> {
                try { server.serve(); } catch (IOException failure) { throw new RuntimeException(failure); }
            });
            thread.start();
            int port = server.port();
            try {
                round(port, 350, 650);
                round(port, 400, 400);
                round(port, 900, 0);
                try (Client easy = new Client(port, "EASY"); Client hard = new Client(port, "HARD")) {
                    check(easy.read().equals("WAIT") && hard.read().equals("WAIT"), "Difficulty queues are isolated");
                    try (Client hard2 = new Client(port, "HARD")) {
                        hard.until("MATCH"); hard2.until("MATCH");
                        check(hard.until("START").equals("START\t1") && hard2.until("START").equals("START\t2"), "Same difficulty pairs");
                        hard2.close();
                        check(hard.until("LEFT").equals("LEFT"), "Peer exit interrupts only its room");
                    }
                    easy.send("PING");
                    check(easy.until("PONG").equals("PONG"), "Other waiting player stays connected");
                }
                try (Client first = new Client(port, "NORMAL"); Client second = new Client(port, "NORMAL")) {
                    first.until("MATCH"); second.until("MATCH");
                    first.until("START"); second.until("START");
                    first.send("UPDATE\t100\t0");
                    second.until("STATE");
                    first.send("UPDATE\t50\t0");
                    check(second.until("LEFT").equals("LEFT"), "Decreasing score rejects the session");
                }
                try (Client first = new Client(port, "EASY"); Client second = new Client(port, "EASY")) {
                    first.until("MATCH"); second.until("MATCH");
                    first.until("START"); second.until("START");
                    first.send("UPDATE\t10\t1");
                    first.send("UPDATE\t20\t0");
                    check(second.until("LEFT").equals("LEFT"), "A dead player cannot revive or change frozen score");
                }
                try (Client first = new Client(port, "HARD"); Client second = new Client(port, "HARD")) {
                    first.until("MATCH"); second.until("MATCH");
                    first.until("START"); second.until("START");
                    first.send("X".repeat(129));
                    check(second.until("LEFT").equals("LEFT"), "Malformed frame closes its room cleanly");
                }
                // Waiting cancellation must not leave a ghost player in the matchmaking queue.
                try (Client old = new Client(port, "NORMAL")) { check(old.read().equals("WAIT"), "Waiting client accepted"); }
                Thread.sleep(100);
                try (Client next = new Client(port, "NORMAL")) { check(next.read().equals("WAIT"), "Cancelled waiting player removed"); }
            } finally {
                server.close();
                thread.join(2000);
                check(!thread.isAlive(), "Server shutdown releases accept loop");
            }
        }
        System.out.println("PASS: " + passed + " battle server checks");
    }

    private static void round(int port, int firstScore, int secondScore) throws Exception {
        try (Client first = new Client(port, "EASY")) {
            check(first.read().equals("WAIT"), "First player waits before game starts");
            try (Client second = new Client(port, "EASY")) {
                check(first.read().equals("MATCH\t1") && second.read().equals("MATCH\t2"), "Both receive MATCH before ready");
                check(first.read().equals("READY\t0\t0") && second.read().equals("READY\t0\t0"), "Both initially unready");
                first.send("READY");
                check(first.read().equals("READY\t1\t0") && second.read().equals("READY\t1\t0"), "One ready does not start round");
                second.send("READY");
                check(first.until("START").equals("START\t1") && second.until("START").equals("START\t2"), "Both ready receive START");
                check(first.read().equals("STATE\t0\t0\t0\t0") && second.read().equals("STATE\t0\t0\t0\t0"), "Initial state agrees");
                // Splitting a frame across writes still produces exactly one message.
                first.output.write("UPDATE\t" + firstScore);
                first.output.flush();
                first.output.write("\t1\n"); first.output.flush();
                String half = "STATE\t" + firstScore + "\t0\t1\t0";
                check(first.read().equals(half) && second.read().equals(half), "First death is relayed without ending game");
                second.send("PING");
                check(second.read().equals("PONG"), "Survivor remains connected after opponent dies");
                second.send("UPDATE\t" + secondScore + "\t0");
                if (secondScore != 0) {
                    String continuing = "STATE\t" + firstScore + "\t" + secondScore + "\t1\t0";
                    check(first.read().equals(continuing) && second.read().equals(continuing), "Dead player still sees live opponent score");
                }
                second.send("UPDATE\t" + secondScore + "\t1");
                String last = "STATE\t" + firstScore + "\t" + secondScore + "\t1\t1";
                check(first.read().equals(last) && second.read().equals(last), "Both receive same terminal state");
                int winner = firstScore == secondScore ? 0 : firstScore > secondScore ? 1 : 2;
                String expected = "RESULT\t" + firstScore + "\t" + secondScore + "\t" + winner;
                check(first.read().equals(expected) && second.read().equals(expected), "Results match including winner or draw");
                check(first.read() == null && second.read() == null, "Finished room closes both transports");
            }
        }
    }
}
