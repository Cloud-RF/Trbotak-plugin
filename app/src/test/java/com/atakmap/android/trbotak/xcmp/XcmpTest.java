package com.atakmap.android.trbotak.xcmp;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import javax.net.SocketFactory;

public class XcmpTest {

    /** Made up; not a real developer key. */
    private static final String KEY =
            "0x11111111,0x22222222,0x33333333,0x44444444,0x9E3779B9";

    private static final byte[] SEED = { 1, 2, 3, 4, 5, 6, 7, 8 };

    // ------------------------------------------------------------- key

    @Test
    public void teaMatchesPublishedVector() {
        // all-zero key and block, standard TEA delta
        assertArrayEquals(new byte[] { 0x41, (byte) 0xEA, 0x3A, 0x0A,
                        (byte) 0x94, (byte) 0xBA, (byte) 0xA9, 0x40 },
                XnlKey.parse("0,0,0,0,0x9E3779B9").encrypt(new byte[8]));
    }

    @Test
    public void keyAcceptsBothOfMotopingsForms() {
        final XnlKey json = XnlKey.parse("{\"index\": 3, \"delta\": \"0x9E3779B9\",\n"
                + " \"key\": [\"0x11111111\", \"0x22222222\", 858993459, \"0x44444444\"]}");
        assertArrayEquals(XnlKey.parse(KEY).encrypt(SEED), json.encrypt(SEED));
        assertEquals(3, json.index);
        assertEquals(0, XnlKey.parse(KEY).index);
        assertEquals(7, XnlKey.parse(KEY + ",7").index);
    }

    @Test
    public void badKeysAreRefusedWithoutEchoingThem() {
        for (String bad : new String[] { null, "", "1,2,3,4", "1,2,3,4,5,6,7",
                "1,2,3,4,secret", "1,2,3,4,0x1FFFFFFFF", "1,2,3,4,-5", "{}",
                "{\"key\":[1,2,3],\"delta\":4}" }) {
            final IllegalArgumentException e = assertThrows(bad,
                    IllegalArgumentException.class, () -> XnlKey.parse(bad));
            assertFalse(e.getMessage().contains("secret"));
        }
        assertFalse(XnlKey.parse(KEY).toString().contains("1111"));
    }

    // ----------------------------------------------------- noise and RSSI

    @Test
    public void rssiIsNegatedFixedPoint() {
        assertEquals(-116.137, XcmpClient.decodeRssi((byte) 0x74, (byte) 0x23), 1e-3);
        assertEquals(-200.0, XcmpClient.decodeRssi((byte) 0xC8, (byte) 0), 1e-9);
        assertNull(XcmpClient.decodeRssi((byte) 0, (byte) 0));
    }

    @Test
    public void noiseFloorPassesOverSpeech() {
        final NoiseFloor n = new NoiseFloor();
        n.add(-122);
        n.add(-121);
        assertNull(n.estimate());
        for (int i = 0; i < 10; i++) {
            n.add(-122);
            n.add(-80);         // somebody else talking half of the time
        }
        assertEquals(-122, n.estimate(), 0);
        for (int i = 0; i < NoiseFloor.WINDOW; i++)
            n.add(-110);        // the floor really rose: old samples must age out
        assertEquals(-110, n.estimate(), 0);
    }

    // --------------------------------------------------- against a fake radio

    /** The radio's half of XNL, enough to authenticate and answer RSSI. */
    private static final class FakeRadio implements AutoCloseable {
        final ServerSocket server;
        final BlockingQueue<Integer> acked = new LinkedBlockingQueue<>();
        volatile int raw = 0x7423;
        volatile Socket current;
        volatile int connections;

        FakeRadio() throws IOException {
            server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
            final Thread t = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket s = server.accept()) {
                        current = s;
                        connections++;
                        serve(s);
                    } catch (IOException ignored) {
                    }
                }
            });
            t.setDaemon(true);
            t.start();
        }

        private void send(Socket s, int op, int proto, int txId, byte[] p)
                throws IOException {
            s.getOutputStream().write(ByteBuffer.allocate(14 + p.length)
                    .putShort((short) (12 + p.length)).putShort((short) op)
                    .put((byte) proto).put((byte) 0).putShort((short) 0)
                    .putShort((short) 1).putShort((short) txId)
                    .putShort((short) p.length).put(p).array());
        }

        private void serve(Socket s) throws IOException {
            final DataInputStream in = new DataInputStream(s.getInputStream());
            send(s, XcmpClient.MASTER_STATUS_BRDCST, 0, 0, new byte[7]);
            while (true) {
                final byte[] f = new byte[in.readUnsignedShort()];
                in.readFully(f);
                final byte[] p = Arrays.copyOfRange(f, 12, f.length);
                switch (f[1]) {
                    case XcmpClient.DEVICE_AUTH_KEY_REQUEST:
                        send(s, XcmpClient.DEVICE_AUTH_KEY_REPLY, 0, 0,
                                ByteBuffer.allocate(10).putShort((short) -2)
                                        .put(SEED).array());
                        break;
                    case XcmpClient.DEVICE_CONN_REQUEST:
                        final boolean ok = Arrays.equals(Arrays.copyOfRange(p, 4, 12),
                                XnlKey.parse(KEY).encrypt(SEED));
                        send(s, XcmpClient.DEVICE_CONN_REPLY, 0, 0,
                                new byte[] { (byte) (ok ? 1 : 0), 5, 0, 2 });
                        break;
                    case XcmpClient.DATA_MSG_ACK:
                        acked.add(((f[8] & 0xFF) << 8) | (f[9] & 0xFF));
                        break;
                    case XcmpClient.DATA_MSG:
                        if (p[0] == 0 && p[1] == XcmpClient.XCMP_RADIO_STATUS) {
                            // unrelated chatter first: must be acked, not mistaken
                            send(s, XcmpClient.DATA_MSG, 1, 0x77,
                                    new byte[] { (byte) 0xB4, 0x01, 0, 2, 9, 9 });
                            send(s, XcmpClient.DATA_MSG, 1, 0x78, new byte[] {
                                    (byte) 0x80, 0x0E, 0, 2,
                                    (byte) (raw >> 8), (byte) raw });
                        }
                        break;
                    default:
                }
            }
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }

    private static XcmpClient connect(FakeRadio radio, String key) throws IOException {
        return XcmpClient.connect(SocketFactory.getDefault(), "127.0.0.1",
                radio.server.getLocalPort(), XnlKey.parse(key), 2000);
    }

    @Test
    public void readsRssiAndAcknowledgesEverything() throws Exception {
        try (FakeRadio radio = new FakeRadio(); XcmpClient c = connect(radio, KEY)) {
            assertEquals(-116.137, c.rssi(), 1e-3);
            radio.raw = 0x5000;
            assertEquals(-80.0, c.rssi(), 0);
            assertEquals(0x77, (int) radio.acked.poll(2, TimeUnit.SECONDS));
            assertEquals(0x78, (int) radio.acked.poll(2, TimeUnit.SECONDS));
        }
    }

    @Test
    public void wrongKeyIsReportedAsRejected() throws Exception {
        try (FakeRadio radio = new FakeRadio()) {
            assertThrows(XcmpClient.RejectedException.class,
                    () -> connect(radio, "1,2,3,4,5"));
        }
    }

    private static final class Events implements SignalMonitor.Listener {
        final BlockingQueue<Double> rssi = new LinkedBlockingQueue<>();
        final BlockingQueue<Double> noise = new LinkedBlockingQueue<>();
        final BlockingQueue<String> errors = new LinkedBlockingQueue<>();

        @Override
        public void onRssi(String key, double lat, double lon, double dbm) {
            assertEquals("30491", key);
            rssi.add(dbm);
        }

        @Override
        public void onNoise(double dbm) {
            noise.add(dbm);
        }

        @Override
        public void onSignalError(String message) {
            errors.add(message);
        }
    }

    private static SignalMonitor monitor(FakeRadio radio, Events events) {
        return new SignalMonitor(new SignalMonitor.Link() {
            @Override
            public SocketFactory socketFactory() {
                return SocketFactory.getDefault();
            }

            @Override
            public String host() {
                return "127.0.0.1";
            }
        }, events, Runnable::run, radio.server.getLocalPort());
    }

    @Test
    public void monitorStaysOffTheNetworkUntilEnabled() throws Exception {
        try (FakeRadio radio = new FakeRadio()) {
            final Events events = new Events();
            final SignalMonitor m = monitor(radio, events);
            m.sample("30491", 1, 2);
            Thread.sleep(1500);         // longer than a tick
            assertEquals(0, radio.connections);

            m.configure(true, false, XnlKey.parse(KEY));
            m.sample("30491", 1, 2);
            assertNotNull(events.rssi.poll(3, TimeUnit.SECONDS));
            assertTrue(events.noise.isEmpty());
            m.stop();
        }
    }

    @Test
    public void monitorEstimatesNoiseOnceQuiet() throws Exception {
        try (FakeRadio radio = new FakeRadio()) {
            final Events events = new Events();
            final SignalMonitor m = monitor(radio, events);
            m.configure(false, true, XnlKey.parse(KEY));
            m.sample("30491", 1, 2);    // RSSI off: only marks the channel busy
            assertEquals(-116.137, events.noise.poll(10, TimeUnit.SECONDS), 1e-3);
            assertTrue(events.rssi.isEmpty());
            m.stop();
        }
    }

    @Test
    public void monitorReportsOneErrorPerOutage() throws Exception {
        try (FakeRadio radio = new FakeRadio()) {
            final Events events = new Events();
            final SignalMonitor m = monitor(radio, events);
            m.configure(true, false, XnlKey.parse("1,2,3,4,5"));
            assertNotNull(events.errors.poll(4, TimeUnit.SECONDS));
            m.sample("30491", 1, 2);
            assertNull(events.errors.poll(1500, TimeUnit.MILLISECONDS));
            assertEquals("a refused key must not be hammered", 1, radio.connections);

            m.configure(true, false, XnlKey.parse(KEY));    // corrected in Settings
            m.sample("30491", 1, 2);
            assertNotNull(events.rssi.poll(3, TimeUnit.SECONDS));
            m.stop();
        }
    }
}
