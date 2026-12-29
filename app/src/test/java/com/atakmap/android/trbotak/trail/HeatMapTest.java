package com.atakmap.android.trbotak.trail;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class HeatMapTest {

    @Test
    public void runsFromBlueToRedAndClampsBeyond() {
        assertEquals(0xFF0000FF, HeatMap.colourFor(-120));
        assertEquals(0xFF00FFFF, HeatMap.colourFor(-105));
        assertEquals(0xFF00FF00, HeatMap.colourFor(-90));
        assertEquals(0xFFFFFF00, HeatMap.colourFor(-75));
        assertEquals(0xFFFF0000, HeatMap.colourFor(-60));
        assertEquals(0xFF0000FF, HeatMap.colourFor(-140));
        assertEquals(0xFFFF0000, HeatMap.colourFor(-20));
        assertEquals(0xFF0080FF, HeatMap.colourFor(-112.5));
    }
}
