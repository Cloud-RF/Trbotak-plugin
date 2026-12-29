package com.atakmap.android.trbotak.xcmp;

/** What a radio's RSSI light shows. */
public enum RssiStatus {
    /** RSSI polling is not enabled. */
    OFF,
    GOOD,
    WEAK,
    /** Close to the limit of reception, or no recent reading. */
    POOR;

    public static final double GOOD_DBM = -95.0;
    public static final double WEAK_DBM = -110.0;

    /** Matches the GPS light, which turns red at the same age. */
    public static final long STALE_MS = 60_000L;

    /** @param dbm last reading, or null if there has never been one */
    public static RssiStatus of(boolean enabled, Double dbm, long ageMs) {
        if (!enabled)
            return OFF;
        if (dbm == null || ageMs >= STALE_MS || dbm < WEAK_DBM)
            return POOR;
        return dbm >= GOOD_DBM ? GOOD : WEAK;
    }
}
