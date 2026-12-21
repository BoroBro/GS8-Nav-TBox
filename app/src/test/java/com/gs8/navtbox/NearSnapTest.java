package com.gs8.navtbox;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class NearSnapTest {
    @Test public void exampleFromAlex164vs100WhileMoving() {
        assertTrue(NearSnap.candidate(164f, 100, 10f, false));
        assertTrue(NearSnap.candidate(164f, 100, 10f, true));
    }
    @Test public void neverRaisesWhenOursIsLessOrEqual() {
        assertFalse(NearSnap.candidate(100f, 100, 10f, true));
        assertFalse(NearSnap.candidate(90f, 100, 10f, true));
        assertFalse(NearSnap.candidate(90f, 100, 0f, true));
    }
    @Test public void movingSmallGapNeedsSwitch() {
        assertFalse(NearSnap.candidate(105f, 100, 10f, false));   // 5 м < 8 м
        assertTrue(NearSnap.candidate(105f, 100, 10f, true));     // 5 м >= 3 м
        assertFalse(NearSnap.candidate(102f, 100, 10f, true));    // 2 м < 3 м
    }
    @Test public void stoppedUsesSmallGapAlways() {
        assertTrue(NearSnap.candidate(104f, 100, 0f, false));
        assertFalse(NearSnap.candidate(102f, 100, 0f, false));
    }
    @Test public void unknownSpeedIsTreatedAsMoving() {
        assertFalse(NearSnap.stopped(-1f));
        assertFalse(NearSnap.candidate(105f, 100, -1f, false));
    }
    @Test public void doesNotSnapIntoZero() {
        assertFalse(NearSnap.candidate(30f, 4, 10f, true));
        assertTrue(NearSnap.candidate(30f, 5, 10f, true));
    }
    @Test public void holdShorterOnlyWhenMovingFull() {
        assertEquals(500, NearSnap.holdMs(false, true));
        assertEquals(700, NearSnap.holdMs(false, false));
        assertEquals(700, NearSnap.holdMs(true, true));
    }
}
