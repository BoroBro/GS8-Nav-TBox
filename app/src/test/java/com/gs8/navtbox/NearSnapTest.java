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
    @Test public void offsetShiftsTarget() {
        // поправка -30: Yango 100 -> цель 70; наша 164 подтягивается к 70, наша 72 уже не тянется (разница 2 м)
        assertEquals(70f, NearSnap.target(100, -30), 0.01f);
        assertTrue(NearSnap.candidate(164f, 100, 10f, true, -30));
        assertFalse(NearSnap.candidate(72f, 100, 10f, true, -30));
        assertTrue(NearSnap.candidate(74f, 100, 10f, true, -30));
        // без поправки как раньше
        assertTrue(NearSnap.candidate(100f, 100, 10f, true, 0) == NearSnap.candidate(100f, 100, 10f, true));
    }
    @Test public void positiveOffsetNeverRaises() {
        // поправка +20: Yango 100 -> цель 120; наша 110 ниже цели — не трогаем
        assertEquals(120f, NearSnap.target(100, 20), 0.01f);
        assertFalse(NearSnap.candidate(110f, 100, 10f, true, 20));
        assertTrue(NearSnap.candidate(130f, 100, 10f, true, 20));
    }
    @Test public void offsetDoesNotZeroCloseManeuver() {
        assertEquals(10f, NearSnap.target(15, -30), 0.01f);
        assertEquals(6f, NearSnap.target(6, -30), 0.01f);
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
