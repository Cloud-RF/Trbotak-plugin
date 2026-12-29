package com.atakmap.android.trbotak.xcmp;

import java.util.ArrayDeque;
import java.util.Arrays;

/**
 * Estimates the noise floor from RSSI readings taken while the channel looked idle.
 *
 * There is no documented XCMP query for noise, but with nobody transmitting the RSSI
 * <i>is</i> the noise. We cannot tell when someone else is talking, so this takes a low
 * percentile of recent readings: speech lifts some samples, and those are passed over.
 */
final class NoiseFloor {

    static final int WINDOW = 30;
    static final int MIN_SAMPLES = 3;

    private final ArrayDeque<Double> samples = new ArrayDeque<>();

    void add(double dbm) {
        samples.addLast(dbm);
        if (samples.size() > WINDOW)
            samples.removeFirst();
    }

    void clear() {
        samples.clear();
    }

    /** @return lower quartile in dBm, or null until there is enough to go on */
    Double estimate() {
        if (samples.size() < MIN_SAMPLES)
            return null;
        final Double[] sorted = samples.toArray(new Double[0]);
        Arrays.sort(sorted);
        return sorted[(sorted.length - 1) / 4];
    }
}
