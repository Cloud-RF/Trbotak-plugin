package com.atakmap.android.trbotak.xcmp;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import javax.net.SocketFactory;

/**
 * Minimal XNL/XCMP client: authenticates to the radio over TCP and reads its RSSI.
 * Port of motoping's lib/xcmp.py.
 *
 * <pre>
 *   frame : len:2 | opcode:2 proto:1 flags:1 dst:2 src:2 txid:2 plen:2 payload
 *
 *   radio -> MASTER_STATUS            our cue, carries the master address
 *   us    -> AUTH_KEY_REQUEST
 *   radio -> AUTH_KEY_REPLY           temp address:2, seed:8
 *   us    -> CONN_REQUEST             ..., TEA(seed)
 *   radio -> CONN_REPLY               result:1, txid base:1, our address:2
 * </pre>
 *
 * Deliberately sends one status query only. Radio Status conditions are not harmless
 * to probe: some reboot or hang certain models.
 *
 * Blocking, and {@link #rssi} is not reentrant: call from one worker thread.
 */
public final class XcmpClient implements Closeable {

    public static final int XNL_PORT = 8002;

    static final int MASTER_STATUS_BRDCST = 0x0002;
    static final int DEVICE_AUTH_KEY_REQUEST = 0x0004;
    static final int DEVICE_AUTH_KEY_REPLY = 0x0005;
    static final int DEVICE_CONN_REQUEST = 0x0006;
    static final int DEVICE_CONN_REPLY = 0x0007;
    static final int DATA_MSG = 0x000B;
    static final int DATA_MSG_ACK = 0x000C;

    static final int PROTO_XNL = 0;
    static final int PROTO_XCMP = 1;

    static final int XCMP_RADIO_STATUS = 0x000E;
    static final int XCMP_DEVINITSTS = 0xB400;
    static final int XCMP_REPLY = 0x8000;
    static final int STATUS_RSSI = 0x02;

    private static final int HEADER = 12;
    private static final int DEVICE_TYPE = 0x0A;
    private static final int CONNECTED = 0x01;

    /** The radio understood us and said no: bad key, or RSSI unsupported. */
    public static class RejectedException extends IOException {
        RejectedException(String message) {
            super(message);
        }
    }

    private static final class Frame {
        int opcode;
        int proto;
        int flags;
        int src;
        int dst;
        int txId;
        byte[] payload;
    }

    private final Socket socket;
    private final DataInputStream in;
    private final OutputStream out;
    private final int timeoutMs;
    private final BlockingQueue<byte[]> replies = new LinkedBlockingQueue<>();

    private volatile boolean closed;
    private int master;
    private volatile int address;
    private int txIdBase;
    private int seq;

    private XcmpClient(Socket socket, int timeoutMs) throws IOException {
        this.socket = socket;
        this.timeoutMs = timeoutMs;
        this.in = new DataInputStream(socket.getInputStream());
        this.out = socket.getOutputStream();
    }

    /** Connects and authenticates; on any failure the socket is already closed. */
    public static XcmpClient connect(SocketFactory factory, String host, int port,
            XnlKey key, int timeoutMs) throws IOException {
        final Socket socket = factory.createSocket();
        try {
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            socket.setSoTimeout(timeoutMs);
            socket.setTcpNoDelay(true);
            final XcmpClient client = new XcmpClient(socket, timeoutMs);
            client.handshake(key);
            return client;
        } catch (IOException | RuntimeException e) {
            socket.close();
            throw e;
        }
    }

    private void handshake(XnlKey key) throws IOException {
        master = await(MASTER_STATUS_BRDCST, 0).src;

        send(DEVICE_AUTH_KEY_REQUEST, PROTO_XNL, 0, 0, 0, new byte[0]);
        final ByteBuffer auth = ByteBuffer.wrap(await(DEVICE_AUTH_KEY_REPLY, 10).payload);
        final int tempAddress = auth.getShort() & 0xFFFF;
        final byte[] seed = new byte[8];
        auth.get(seed);

        send(DEVICE_CONN_REQUEST, PROTO_XNL, 0, tempAddress, 0,
                ByteBuffer.allocate(12)
                        .putShort((short) 0)            // no preferred address
                        .put((byte) DEVICE_TYPE)
                        .put((byte) key.index)
                        .put(key.encrypt(seed)).array());

        final byte[] reply = await(DEVICE_CONN_REPLY, 1).payload;
        if (reply[0] != CONNECTED)
            throw new RejectedException("the radio rejected the developer key");
        if (reply.length < 4)
            throw new IOException("short XNL connection reply");
        txIdBase = reply[1] & 0xFF;
        address = ((reply[2] & 0xFF) << 8) | (reply[3] & 0xFF);

        // from here the reader thread owns the input; it must run continuously
        // because the radio expects every message it volunteers to be acknowledged
        socket.setSoTimeout(0);
        final Thread rx = new Thread(this::readLoop, "trbotak-xnl-rx");
        rx.setDaemon(true);
        rx.start();

        sendXcmp(ByteBuffer.allocate(11).putShort((short) XCMP_DEVINITSTS)
                .putInt(0).put((byte) 0).put((byte) DEVICE_TYPE)
                .put(new byte[3]).array());
    }

    /**
     * Current RSSI in dBm, or null when the radio has no reading.
     *
     * Two bytes of unsigned 8.8 fixed point holding the magnitude: 0x7423 is -116.14.
     * Repeaters return a second pair for slot 2, which is ignored.
     */
    public Double rssi() throws IOException {
        replies.clear();        // a late answer to a request that timed out
        sendXcmp(new byte[] { 0, XCMP_RADIO_STATUS, STATUS_RSSI });

        final byte[] body;
        try {
            body = replies.poll(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
        if (body == null)
            throw new IOException(closed ? "radio closed the connection"
                    : "no reply to the RSSI request");
        // result:1 condition:1 data
        if (body.length < 1 || body[0] != 0)
            throw new RejectedException("the radio refused the RSSI request");
        if (body.length < 4)
            throw new IOException("short RSSI reply");
        return decodeRssi(body[2], body[3]);
    }

    static Double decodeRssi(byte whole, byte fraction) {
        final int raw = ((whole & 0xFF) << 8) | (fraction & 0xFF);
        return raw == 0 ? null : -raw / 256.0;
    }

    @Override
    public void close() {
        closed = true;
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    // -------------------------------------------------------------- framing

    private void readLoop() {
        try {
            while (!closed) {
                final Frame f = receive();
                if (f.opcode != DATA_MSG)
                    continue;
                acknowledge(f);
                if (f.proto != PROTO_XCMP || f.payload.length < 4)
                    continue;
                final int opcode = ((f.payload[0] & 0xFF) << 8) | (f.payload[1] & 0xFF);
                if (opcode == (XCMP_RADIO_STATUS | XCMP_REPLY)
                        && f.payload[3] == STATUS_RSSI)
                    replies.add(Arrays.copyOfRange(f.payload, 2, f.payload.length));
            }
        } catch (IOException | RuntimeException e) {
            close();            // the next rssi() fails and the owner reconnects
        }
    }

    private Frame await(int opcode, int minPayload) throws IOException {
        // bounded, so a chatty peer that never authenticates us cannot hold on forever
        final long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        while (System.nanoTime() < deadline) {
            final Frame f = receive();
            if (f.opcode == opcode) {
                if (f.payload.length < minPayload)
                    throw new IOException("short XNL frame");
                return f;
            }
            if (f.opcode == DATA_MSG)
                acknowledge(f);
        }
        throw new IOException("XNL handshake timed out");
    }

    private Frame receive() throws IOException {
        final byte[] body = new byte[in.readUnsignedShort()];
        in.readFully(body);
        if (body.length < HEADER)
            throw new EOFException("malformed XNL frame");
        final ByteBuffer b = ByteBuffer.wrap(body);
        final Frame f = new Frame();
        f.opcode = b.getShort() & 0xFFFF;
        f.proto = b.get() & 0xFF;
        f.flags = b.get() & 0xFF;
        f.dst = b.getShort() & 0xFFFF;
        f.src = b.getShort() & 0xFFFF;
        f.txId = b.getShort() & 0xFFFF;
        f.payload = new byte[Math.min(b.getShort() & 0xFFFF, b.remaining())];
        b.get(f.payload);
        return f;
    }

    private void acknowledge(Frame f) throws IOException {
        write(DATA_MSG_ACK, f.proto, f.flags, f.src,
                address != 0 ? address : f.dst, f.txId, new byte[0]);
    }

    private void sendXcmp(byte[] payload) throws IOException {
        seq = (seq + 1) & 0x07;
        send(DATA_MSG, PROTO_XCMP, seq, address, (txIdBase << 8) | seq, payload);
    }

    private void send(int opcode, int proto, int flags, int src, int txId,
            byte[] payload) throws IOException {
        write(opcode, proto, flags, master, src, txId, payload);
    }

    /** Synchronized: acknowledgements come from the reader thread. */
    private synchronized void write(int opcode, int proto, int flags, int dst, int src,
            int txId, byte[] payload) throws IOException {
        out.write(ByteBuffer.allocate(2 + HEADER + payload.length)
                .putShort((short) (HEADER + payload.length))
                .putShort((short) opcode).put((byte) proto).put((byte) flags)
                .putShort((short) dst).putShort((short) src).putShort((short) txId)
                .putShort((short) payload.length).put(payload).array());
        out.flush();
    }
}
