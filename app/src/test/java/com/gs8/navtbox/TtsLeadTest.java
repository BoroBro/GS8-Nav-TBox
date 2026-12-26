package com.gs8.navtbox;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class TtsLeadTest {
    @Test public void silentBeyondLead() {
        assertEquals(TtsAnnouncer.SILENT, TtsAnnouncer.distBucket(301, 300));
        assertEquals(1, TtsAnnouncer.distBucket(300, 300));
        assertEquals(1, TtsAnnouncer.distBucket(81, 300));
    }
    @Test public void secondCallNearManeuver() {
        assertEquals(0, TtsAnnouncer.distBucket(80, 300));
        assertEquals(0, TtsAnnouncer.distBucket(0, 1000));
    }
    @Test public void shortLeadSingleCall() {
        assertEquals(1, TtsAnnouncer.distBucket(60, 100));
        assertEquals(1, TtsAnnouncer.distBucket(150, 150));
    }
    @Test public void unknownDistance() { assertEquals(-1, TtsAnnouncer.distBucket(-1, 300)); }
}
