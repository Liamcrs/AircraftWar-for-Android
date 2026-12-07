package edu.hitsz.network;

import java.io.IOException;
import java.io.Reader;

/** UTF-8, newline-delimited tab-separated frames. Both endpoints share this contract. */
public final class BattleProtocol {
    private BattleProtocol() { }
    public static final int DEFAULT_PORT = 8888;
    public static final int MAX_FRAME = 128;

    public static String readLine(Reader reader) throws IOException {
        StringBuilder line = new StringBuilder();
        int value;
        while ((value = reader.read()) != -1) {
            if (value == '\n') return line.toString();
            if (value == '\r' || line.length() >= MAX_FRAME) throw new IOException("Invalid frame length");
            line.append((char) value);
        }
        if (line.length() != 0) throw new IOException("Incomplete frame");
        return null;
    }

    public static String[] fields(String line, String type, int count) throws IOException {
        String[] fields = line.split("\t", -1);
        if (fields.length != count || !fields[0].equals(type)) throw new IOException("Unexpected " + type + " frame");
        return fields;
    }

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

    public static String update(int score, boolean dead) { return "UPDATE\t" + score + "\t" + (dead ? 1 : 0); }
}
