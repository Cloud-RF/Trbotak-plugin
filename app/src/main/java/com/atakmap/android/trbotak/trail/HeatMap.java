package com.atakmap.android.trbotak.trail;

/** RSSI to colour: blue is weak, through cyan, green and yellow to red for strong. */
public final class HeatMap {

    /** About where a DMR receiver stops decoding. */
    public static final double WEAK_DBM = -120.0;
    public static final double STRONG_DBM = -60.0;

    private static final int[] STOPS = {
            0x0000FF, 0x00FFFF, 0x00FF00, 0xFFFF00, 0xFF0000 };

    private HeatMap() {
    }

    /** @return opaque ARGB; readings beyond either end take that end's colour */
    public static int colourFor(double dbm) {
        final double t = (dbm - WEAK_DBM) / (STRONG_DBM - WEAK_DBM);
        final double scaled = Math.max(0, Math.min(1, t)) * (STOPS.length - 1);
        final int i = Math.min((int) scaled, STOPS.length - 2);
        final double f = scaled - i;

        int rgb = 0;
        for (int shift = 16; shift >= 0; shift -= 8) {
            final int a = (STOPS[i] >> shift) & 0xFF;
            final int b = (STOPS[i + 1] >> shift) & 0xFF;
            rgb |= (int) Math.round(a + (b - a) * f) << shift;
        }
        return 0xFF000000 | rgb;
    }
}
