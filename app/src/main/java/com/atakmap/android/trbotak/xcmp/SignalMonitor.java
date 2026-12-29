package com.atakmap.android.trbotak.xcmp;

import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import javax.net.SocketFactory;

/**
 * Reads RSSI and estimates noise from the radio this device is attached to.
 *
 * XCMP reports what the <i>attached</i> radio hears, not what a polled radio hears. So
 * RSSI is sampled right after a radio's position arrives, while that transmission is
 * the last thing on the air, and noise is sampled only once the channel has gone quiet.
 *
 * Connects only while something is enabled. Everything touching the network runs on
 * one worker thread; the listener is called through the supplied executor.
 */
public final class SignalMonitor {

    public interface Listener {
        /** RSSI belonging to the position passed to {@link #sample}. */
        void onRssi(String radioKey, double lat, double lon, double dbm);

        /** Updated noise estimate. */
        void onNoise(double dbm);

        /** Called once per outage rather than once per retry. */
        void onSignalError(String message);
    }

    /** Where the radio is right now. Re-read on every connect, as links come and go. */
    public interface Link {
        SocketFactory socketFactory();

        /** @return the radio's address, or null when it cannot be determined */
        String host();
    }

    /** A reading taken later than this describes something other than the fix. */
    private static final long MAX_SAMPLE_DELAY_MS = 2_000L;

    /** Quiet time after hearing a radio before a reading counts as noise. */
    private static final long IDLE_AFTER_MS = 3_000L;

    private static final long TICK_MS = 1_000L;
    private static final int TIMEOUT_MS = 4_000;
    private static final long MIN_BACKOFF_MS = 5_000L;
    private static final long MAX_BACKOFF_MS = 60_000L;

    private final Listener listener;
    private final Executor callbacks;
    private final Link link;
    private final int port;
    private final ScheduledExecutorService worker =
            Executors.newSingleThreadScheduledExecutor(r -> {
                final Thread t = new Thread(r, "trbotak-xcmp");
                t.setDaemon(true);
                return t;
            });

    private volatile boolean rssiEnabled;
    private volatile boolean noiseEnabled;
    private volatile long lastHeard;

    // worker thread only
    private final NoiseFloor noise = new NoiseFloor();
    private XnlKey key;
    private XcmpClient client;
    private long retryAt;
    private long backoff = MIN_BACKOFF_MS;
    private boolean errorReported;

    public SignalMonitor(Link link, Listener listener, Executor callbacks) {
        this(link, listener, callbacks, XcmpClient.XNL_PORT);
    }

    SignalMonitor(Link link, Listener listener, Executor callbacks, int port) {
        this.link = link;
        this.listener = listener;
        this.callbacks = callbacks;
        this.port = port;
        lastHeard = now();
        worker.scheduleWithFixedDelay(this::tick, TICK_MS, TICK_MS, TimeUnit.MILLISECONDS);
    }

    /** Applies settings, dropping any connection so a new address or key is used. */
    public void configure(boolean rssi, boolean noiseFloor, XnlKey newKey) {
        rssiEnabled = rssi && newKey != null;
        noiseEnabled = noiseFloor && newKey != null;
        submit(() -> {
            key = newKey;
            disconnect();
            noise.clear();
            retryAt = 0;
            backoff = MIN_BACKOFF_MS;
            errorReported = false;
        });
    }

    /** Any reply from any radio: the channel was just in use. */
    public void heard() {
        lastHeard = now();
    }

    /** Reads RSSI for a position that has just arrived. No-op when disabled. */
    public void sample(String radioKey, double lat, double lon) {
        heard();
        if (!rssiEnabled)
            return;
        final long requested = now();
        submit(() -> {
            if (!rssiEnabled || now() - requested > MAX_SAMPLE_DELAY_MS)
                return;
            final Double dbm = read();
            // connecting may have eaten the time budget
            if (dbm != null && now() - requested <= MAX_SAMPLE_DELAY_MS)
                callbacks.execute(() -> listener.onRssi(radioKey, lat, lon, dbm));
        });
    }

    public void stop() {
        rssiEnabled = false;
        noiseEnabled = false;
        submit(this::disconnect);
        worker.shutdown();
    }

    // -------------------------------------------------------- worker thread

    private void tick() {
        try {
            if (!rssiEnabled && !noiseEnabled)
                return;
            if (!noiseEnabled) {
                connectIfDue();     // so the first fix does not wait on a handshake
                return;
            }
            if (now() - lastHeard < IDLE_AFTER_MS)
                return;
            final long before = lastHeard;
            final Double dbm = read();
            if (dbm == null || before != lastHeard)
                return;             // somebody reported while we were reading
            noise.add(dbm);
            final Double floor = noise.estimate();
            if (floor != null)
                callbacks.execute(() -> listener.onNoise(floor));
        } catch (RuntimeException e) {
            // an escaping exception would cancel the schedule
            fail(String.valueOf(e.getMessage()), false);
        }
    }

    private Double read() {
        if (!connectIfDue())
            return null;
        try {
            final Double dbm = client.rssi();
            backoff = MIN_BACKOFF_MS;
            errorReported = false;
            return dbm;
        } catch (IOException e) {
            fail(e.getMessage(), e instanceof XcmpClient.RejectedException);
            return null;
        }
    }

    private boolean connectIfDue() {
        if (client != null)
            return true;
        if (key == null || now() < retryAt)
            return false;
        final String host = link.host();
        if (host == null) {
            fail("radio address unknown, set it in Settings", false);
            return false;
        }
        try {
            client = XcmpClient.connect(link.socketFactory(), host, port, key, TIMEOUT_MS);
            return true;
        } catch (IOException | RuntimeException e) {
            fail(e.getMessage(), e instanceof XcmpClient.RejectedException);
            return false;
        }
    }

    private void fail(String message, boolean rejected) {
        disconnect();
        // retrying a refused key quickly achieves nothing and may upset the radio
        if (rejected)
            backoff = MAX_BACKOFF_MS;
        retryAt = now() + backoff;
        backoff = Math.min(backoff * 2, MAX_BACKOFF_MS);
        if (!errorReported) {
            errorReported = true;
            callbacks.execute(() -> listener.onSignalError(
                    Objects.toString(message, "connection failed")));
        }
    }

    private void disconnect() {
        if (client != null) {
            client.close();
            client = null;
        }
    }

    private void submit(Runnable task) {
        try {
            worker.execute(task);
        } catch (RejectedExecutionException ignored) {
            // stopped
        }
    }

    /** Monotonic: wall-clock steps when GPS time arrives must not stall us. */
    private static long now() {
        return System.nanoTime() / 1_000_000L;
    }
}
