package com.atakmap.android.trbotak.xcmp;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The developer key set that authenticates an XNL connection: four 32-bit words, a
 * delta, and the auth index it belongs to.
 *
 * Issued by Motorola to its application developers and never shipped with this
 * plugin; the operator enters their own in Settings.
 */
public final class XnlKey {

    private static final String NUMBER = "(0[xX][0-9a-fA-F]+|[0-9]+)";
    private static final Pattern JSON_KEY = Pattern.compile("\"key\"\\s*:\\s*\\[([^\\]]*)\\]");
    private static final Pattern JSON_DELTA =
            Pattern.compile("\"delta\"\\s*:\\s*\"?" + NUMBER);
    private static final Pattern JSON_INDEX =
            Pattern.compile("\"index\"\\s*:\\s*\"?" + NUMBER);

    private static final int ROUNDS = 32;

    private final int[] k;
    private final int delta;
    final int index;

    private XnlKey(int[] k, int delta, int index) {
        this.k = k;
        this.delta = delta;
        this.index = index;
    }

    /**
     * Accepts "k0,k1,k2,k3,delta[,index]" or the contents of an xnl_key.json, the two
     * forms motoping uses. Numbers are decimal or 0x-prefixed hex.
     *
     * @throws IllegalArgumentException never quoting the input, which is a secret
     */
    public static XnlKey parse(String text) {
        final String s = text == null ? "" : text.trim();
        final String[] words;
        String delta = null;
        String index = "0";

        if (s.startsWith("{")) {
            final Matcher key = JSON_KEY.matcher(s);
            final Matcher d = JSON_DELTA.matcher(s);
            final Matcher i = JSON_INDEX.matcher(s);
            if (!key.find() || !d.find())
                throw new IllegalArgumentException("key JSON needs \"key\" and \"delta\"");
            words = key.group(1).replace("\"", "").split(",");
            delta = d.group(1);
            if (i.find())
                index = i.group(1);
            if (words.length != 4)
                throw new IllegalArgumentException("key must have exactly 4 words");
        } else {
            words = s.split(",");
            if (words.length != 5 && words.length != 6)
                throw new IllegalArgumentException("expected k0,k1,k2,k3,delta[,index]");
            delta = words[4];
            if (words.length == 6)
                index = words[5];
        }

        final int[] k = new int[4];
        for (int n = 0; n < 4; n++)
            k[n] = (int) number(words[n], 0xFFFFFFFFL);
        return new XnlKey(k, (int) number(delta, 0xFFFFFFFFL), (int) number(index, 0xFF));
    }

    private static long number(String text, long max) {
        final String t = text.trim();
        long v = -1;
        try {
            v = t.startsWith("0x") || t.startsWith("0X")
                    ? Long.parseLong(t.substring(2), 16) : Long.parseLong(t);
        } catch (NumberFormatException ignored) {
            // falls through to the range check, whose message omits the value
        }
        if (v < 0 || v > max)
            throw new IllegalArgumentException("key contains an invalid number");
        return v;
    }

    /** TEA over one 8-byte block, big-endian. Answers the radio's auth challenge. */
    byte[] encrypt(byte[] block) {
        if (block.length != 8)
            throw new IllegalArgumentException("TEA block must be 8 bytes");
        final java.nio.ByteBuffer in = java.nio.ByteBuffer.wrap(block);
        int v0 = in.getInt();
        int v1 = in.getInt();
        int sum = 0;
        for (int n = 0; n < ROUNDS; n++) {
            sum += delta;
            v0 += ((v1 << 4) + k[0]) ^ (v1 + sum) ^ ((v1 >>> 5) + k[1]);
            v1 += ((v0 << 4) + k[2]) ^ (v0 + sum) ^ ((v0 >>> 5) + k[3]);
        }
        return java.nio.ByteBuffer.allocate(8).putInt(v0).putInt(v1).array();
    }

    /** Redacted, so a stray log line cannot leak it. */
    @Override
    public String toString() {
        return "XnlKey[redacted]";
    }
}
