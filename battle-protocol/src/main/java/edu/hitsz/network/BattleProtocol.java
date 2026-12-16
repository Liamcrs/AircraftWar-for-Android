package edu.hitsz.network;

import java.io.IOException;
import java.io.Reader;

/** UTF-8, newline-delimited tab-separated frames. Both endpoints share this contract. */
// 本模块供 Android 和 Java 服务端共用，避免双方格式不一致。
// 基础流程：JOIN → WAIT/MATCH → READY → ROUND/START → UPDATE/STATE → RESULT。
// 复活拓展：HOLD/PENDING → REVIVE/REVIVED 或 GIVEUP/EXPIRED；先学基础，再读拓展。
public final class BattleProtocol {
    private BattleProtocol() { }
    public static final int DEFAULT_PORT = 8888;
    public static final int MAX_FRAME = 128;

    // TCP 是字节流，一次发送不对应一次读取；读到换行才认为一条消息完整。
    // 制表符分隔字段，换行分隔消息；长度限制避免异常消息无限占用内存。
    public static String readLine(Reader reader) throws IOException {
        StringBuilder line = new StringBuilder();
        int value;
        while ((value = reader.read()) != -1) {
            if (value == '\n') return line.toString();
            // 换行是协议的消息边界：分几次到达的内容会在此拼完整，连续到达的消息也按各自换行分别读取。
            if (value == '\r' || line.length() >= MAX_FRAME) throw new IOException("Invalid frame length");
            line.append((char) value);
        }
        if (line.length() != 0) throw new IOException("Incomplete frame");
        return null;
    }

    // 拆分后同时检查消息类型和字段数；保留末尾空字段，避免把缺失参数误判为合法。
    public static String[] fields(String line, String type, int count) throws IOException {
        String[] fields = line.split("\t", -1);
        if (fields.length != count || !fields[0].equals(type)) throw new IOException("Unexpected " + type + " frame");
        return fields;
    }

    // 只接收非负十进制 int，格式错误或溢出统一转换为协议 IOException。
    public static int number(String value) throws IOException {
        try {
            if (!value.matches("0|[1-9][0-9]{0,9}")) throw new NumberFormatException();
            return Integer.parseInt(value);
        } catch (NumberFormatException failure) { throw new IOException("Invalid number", failure); }
    }

    public static boolean dead(String value) throws IOException {
        if (!value.equals("0") && !value.equals("1")) throw new IOException("Invalid player state");
        return value.equals("1");
    }

    public static boolean validDifficulty(String value) {
        return value.equals("EASY") || value.equals("NORMAL") || value.equals("HARD");
    }

    // 得分且存活时生成 UPDATE、300、0 三个字段；发送端另补消息结尾换行。
    public static String update(int score, boolean dead) { return "UPDATE\t" + score + "\t" + (dead ? 1 : 0); }
}
