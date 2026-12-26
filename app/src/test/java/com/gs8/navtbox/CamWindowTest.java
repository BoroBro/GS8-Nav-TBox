package com.gs8.navtbox;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class CamWindowTest {
    @Test public void table() {
        assertEquals(500, TtsAnnouncer.camWindow(90, 100f, 500));
        assertEquals(300, TtsAnnouncer.camWindow(90, 70f, 500));   // лимит 80+, но едем не выше 80
        assertEquals(300, TtsAnnouncer.camWindow(60, 50f, 500));
        assertEquals(200, TtsAnnouncer.camWindow(50, 40f, 500));
        assertEquals(120, TtsAnnouncer.camWindow(30, 20f, 500));
    }
    @Test public void reachFiveSeconds() {
        assertEquals(138, TtsAnnouncer.camWindow(30, 100f, 500));   // 100 км/ч * 5 с
        assertEquals(700, TtsAnnouncer.camWindow(120, 130f, 700));
    }
}
