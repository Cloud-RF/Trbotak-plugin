package com.atakmap.android.trbotak.xcmp;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class RssiStatusTest {

    @Test
    public void followsStrengthUntilStale() {
        assertEquals(RssiStatus.GOOD, RssiStatus.of(true, -95.0, 0));
        assertEquals(RssiStatus.WEAK, RssiStatus.of(true, -95.1, 0));
        assertEquals(RssiStatus.WEAK, RssiStatus.of(true, -110.0, 59_999));
        assertEquals(RssiStatus.POOR, RssiStatus.of(true, -110.1, 0));
        assertEquals(RssiStatus.POOR, RssiStatus.of(true, -60.0, 60_000));
        assertEquals(RssiStatus.POOR, RssiStatus.of(true, null, 0));
    }

    @Test
    public void offWinsOverAnyReading() {
        assertEquals(RssiStatus.OFF, RssiStatus.of(false, null, 0));
        assertEquals(RssiStatus.OFF, RssiStatus.of(false, -60.0, 0));
    }
}
