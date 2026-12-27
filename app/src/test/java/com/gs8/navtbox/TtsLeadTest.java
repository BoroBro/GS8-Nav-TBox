package com.gs8.navtbox;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TtsLeadTest {
    @Test public void silentBeyondLead() {
        assertEquals(TtsAnnouncer.SILENT, TtsAnnouncer.distBucket(301, 300));
        assertEquals(1, TtsAnnouncer.distBucket(300, 300));
        assertEquals(1, TtsAnnouncer.distBucket(81, 300));
    }
    @Test public void singlePhraseNoRepeat() {
        assertEquals(1, TtsAnnouncer.distBucket(80, 300));
        assertEquals(1, TtsAnnouncer.distBucket(0, 1000));
    }
    @Test public void selectedManeuversOnly() {
        int mask = TtsAnnouncer.M_UTURN | TtsAnnouncer.M_ROUND | TtsAnnouncer.M_SHARP | TtsAnnouncer.M_FINISH;
        assertTrue(TtsAnnouncer.allowed(NavParsers.TBT_BACK_LEFT, 30f, true, mask, true, 60));
        assertTrue(TtsAnnouncer.allowed(NavParsers.TBT_ENTER_RROUND, 30f, true, mask, true, 60));
        assertFalse("обычный поворот на малой скорости молчит", TtsAnnouncer.allowed(NavParsers.TBT_RIGHT, 40f, true, mask, true, 60));
        assertTrue("поворот на скорости выше порога", TtsAnnouncer.allowed(NavParsers.TBT_RIGHT, 70f, true, mask, true, 60));
        assertFalse("порог выключен", TtsAnnouncer.allowed(NavParsers.TBT_RIGHT, 70f, true, mask, false, 60));
        assertFalse("«прямо» на скорости не считается поворотом", TtsAnnouncer.allowed(NavParsers.TBT_AHEAD, 90f, true, mask, true, 60));
        assertTrue("все манёвры", TtsAnnouncer.allowed(NavParsers.TBT_RIGHT, 10f, false, 0, false, 60));
        assertFalse("неизвестный тип молчит всегда", TtsAnnouncer.allowed(NavParsers.TBT_UNKNOWN, 90f, false, mask, true, 60));
    }
    @Test public void shortLeadSingleCall() {
        assertEquals(1, TtsAnnouncer.distBucket(60, 100));
        assertEquals(1, TtsAnnouncer.distBucket(150, 150));
    }
    @Test public void unknownDistance() { assertEquals(-1, TtsAnnouncer.distBucket(-1, 300)); }
}
