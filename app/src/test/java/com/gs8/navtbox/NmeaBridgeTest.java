package com.gs8.navtbox;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class NmeaBridgeTest {
    @Test public void formatMatchesDaemonContract() {
        // lat,lon,speed_ms,bearing_deg,acc_m,sats,utc_ms (формат gpsbridge)
        assertEquals("55.713193,37.569620,0.96,93.0,2.0,16,1766272000000",
            NmeaBridge.format(55.713193, 37.569620, 0.96f, 93f, 2f, 16, 1766272000000L));
    }

    @Test public void formatUsesDotAndClampsNegativeSpeed() {
        java.util.Locale old = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(new java.util.Locale("ru", "RU"));
            String s = NmeaBridge.format(-1.5, 2.25, -3f, 10f, 5f, 8, 1L);
            assertFalse(s, s.contains(" "));
            assertEquals("-1.500000,2.250000,0.00,10.0,5.0,8,1", s);
        } finally { java.util.Locale.setDefault(old); }
    }

    @Test public void gateAcceptsFreshAccurateFix() {
        assertTrue(NmeaBridge.eligible(0, 2f, 16));
        assertTrue(NmeaBridge.eligible(2999, 25f, 4));
        assertNull(NmeaBridge.reject(500, 5f, 10));
    }

    @Test public void gateRejectsStaleInaccurateOrFewSats() {
        assertFalse(NmeaBridge.eligible(3000, 5f, 10));      // устарел
        assertFalse(NmeaBridge.eligible(-1, 5f, 10));        // не было данных
        assertFalse(NmeaBridge.eligible(100, 25.1f, 10));    // неточный
        assertFalse(NmeaBridge.eligible(100, 0f, 10));       // точность неизвестна
        assertFalse(NmeaBridge.eligible(100, 5f, 3));        // мало спутников
        assertFalse(NmeaBridge.eligible(100, 5f, -1));       // число спутников неизвестно
        assertNotNull(NmeaBridge.reject(5000, 5f, 10));
    }

    @Test public void disabledSendsNothing() {
        NmeaBridge b = new NmeaBridge();
        long before = NmeaBridge.sent;
        assertFalse(b.tick(false, 55, 37, 1, 0, 2, 12, 100, 1000, 1000));
        assertEquals(before, NmeaBridge.sent);
        assertFalse(b.tick(true, 55, 37, 1, 0, 2, 12, 5000, 1000, 1000)); // устарел
        assertEquals(before, NmeaBridge.sent);
    }

    @Test public void sendsDatagramToLoopback() throws Exception {
        java.net.DatagramSocket rx;
        try { rx = new java.net.DatagramSocket(NmeaBridge.PORT, java.net.InetAddress.getByName("127.0.0.1")); }
        catch (java.net.SocketException e) { return; }   // порт занят на CI: пропускаем
        try {
            rx.setSoTimeout(2000);
            NmeaBridge b = new NmeaBridge();
            assertTrue(b.tick(true, 55.5, 37.5, 3f, 90f, 4f, 9, 200, 1000, 1700000000000L));
            java.net.DatagramPacket p = new java.net.DatagramPacket(new byte[128], 128);
            rx.receive(p);
            assertEquals("55.500000,37.500000,3.00,90.0,4.0,9,1699999999800",
                new String(p.getData(), 0, p.getLength(), "US-ASCII"));
            b.close();
        } finally { rx.close(); }
    }

    @Test public void speedModeAsIsKeepsPacketSpeed() {
        assertEquals(5f, NmeaBridge.pickSpeed(NmeaBridge.SPD_AS_IS, 5f, 16.67f, 100), 1e-6);
    }

    @Test public void speedModeCanUsesRawCanWhenFresh() {
        assertEquals(16.67f, NmeaBridge.pickSpeed(NmeaBridge.SPD_CAN, 15f, 16.67f, 500), 1e-6);
        assertEquals(0f, NmeaBridge.pickSpeed(NmeaBridge.SPD_CAN, 2.5f, 0f, 500), 1e-6); // светофор: честный ноль
    }

    @Test public void speedModeCanFallsBackWithoutFreshCan() {
        assertEquals(15f, NmeaBridge.pickSpeed(NmeaBridge.SPD_CAN, 15f, 16.67f, 2000), 1e-6); // устарела
        assertEquals(15f, NmeaBridge.pickSpeed(NmeaBridge.SPD_CAN, 15f, -1f, -1), 1e-6);      // CAN не шёл
        assertEquals(15f, NmeaBridge.pickSpeed(NmeaBridge.SPD_CLUSTER, 15f, -1f, -1), 1e-6);
    }

    @Test public void speedModeClusterUsesDashboardTable() {
        assertEquals(24f / 3.6f, NmeaBridge.pickSpeed(NmeaBridge.SPD_CLUSTER, 0f, 20f / 3.6f, 100), 1e-4);
        assertEquals(107f / 3.6f, NmeaBridge.pickSpeed(NmeaBridge.SPD_CLUSTER, 0f, 100f / 3.6f, 100), 1e-4);
    }

    @Test public void locOutModesRouteBridgeAndMock() {
        // по умолчанию («как сейчас») поведение прежнее: мост по своему переключателю, mock разрешён
        assertFalse(BridgeService.bridgeWanted(BridgeService.LOC_AS_IS, false));
        assertTrue(BridgeService.bridgeWanted(BridgeService.LOC_AS_IS, true));
        assertTrue(BridgeService.mockAllowed(BridgeService.LOC_AS_IS));
        // только mock: мост молчит даже при включённом nmea_bridge
        assertFalse(BridgeService.bridgeWanted(BridgeService.LOC_MOCK, true));
        assertTrue(BridgeService.mockAllowed(BridgeService.LOC_MOCK));
        // только x7_gps: мост включён принудительно, mock запрещён
        assertTrue(BridgeService.bridgeWanted(BridgeService.LOC_X7, false));
        assertFalse(BridgeService.mockAllowed(BridgeService.LOC_X7));
    }

    @Test public void boxModeKeepsBridgeAndMockOff() {
        assertFalse(BridgeService.bridgeWanted(BridgeService.LOC_BOX, true));
        assertFalse(BridgeService.mockAllowed(BridgeService.LOC_BOX));
    }

    @Test public void classifiesGpsFixSource() {
        assertEquals(BridgeService.SRC_MOCK, BridgeService.classifyFix(true, 100, 0));
        assertEquals(BridgeService.SRC_BRIDGE, BridgeService.classifyFix(false, 400, 3));
        assertEquals(BridgeService.SRC_OTHER, BridgeService.classifyFix(false, 5000, 3));   // мост давно молчал
        assertEquals(BridgeService.SRC_OTHER, BridgeService.classifyFix(false, 400, 500));  // координаты не наши
        assertEquals(BridgeService.SRC_OTHER, BridgeService.classifyFix(false, -1, 1e9));   // мост не слал
    }

    @Test public void directNmeaMatchesDaemonFormat() {
        // 2025-12-22 12:00:00.50 UTC (1766404800500), как в gpsbridge.c build_nmea
        String s = NmeaBridge.buildNmea(55.73392, 37.72672, 10f, 93f, 2f, 16, 1766404800500L);
        String[] l = s.split("\r\n");
        assertEquals(2, l.length);
        assertTrue(l[0], l[0].startsWith("$GPGGA,120000.50,5544.03520,N,03743.60320,E,1,16,0.8,0.0,M,0.0,M,,*"));
        assertTrue(l[1], l[1].startsWith("$GPRMC,120000.50,A,5544.03520,N,03743.60320,E,19.4,93.0,"));
        assertTrue(l[1], l[1].contains(",221225,,,A*"));
        for (String x : l) {   // контрольная сумма сходится
            int star = x.indexOf('*');
            assertEquals(x, String.format("%02X", NmeaBridge.checksum(x.substring(0, star + 1))), x.substring(star + 1));
        }
    }

    @Test public void directNmeaHandlesSouthWestAndMinuteRollover() {
        String s = NmeaBridge.buildNmea(-33.9999999, -70.0, 0f, -90f, 50f, 120, 1766404800000L);
        assertTrue(s, s.contains(",3400.00000,S,07000.00000,W,"));   // 59.999999 -> 60 мин -> 34°00'
        assertTrue(s, s.contains(",1,99,9.9,"));                      // спутники и hdop зажаты
        assertTrue(s, s.contains(",270.0,"));                         // курс -90 -> 270
    }

    @Test public void extrapolateMovesAlongBearing() {
        double[] n = NmeaBridge.extrapolate(55.0, 37.0, 10f, 0f, 1.0);      // на север 10 м
        assertEquals(55.0 + 10 / 111320.0, n[0], 1e-9); assertEquals(37.0, n[1], 1e-9);
        double[] e = NmeaBridge.extrapolate(55.0, 37.0, 10f, 90f, 1.0);     // на восток 10 м
        assertEquals(55.0, e[0], 1e-9); assertTrue(e[1] > 37.0);
        double[] s = NmeaBridge.extrapolate(55.0, 37.0, 0.2f, 90f, 1.0);    // стоим: не двигаем
        assertEquals(55.0, s[0], 0); assertEquals(37.0, s[1], 0);
        double[] cap = NmeaBridge.extrapolate(55.0, 37.0, 10f, 0f, 30.0);   // потолок 3 с
        assertEquals(55.0 + 30 / 111320.0, cap[0], 1e-9);
    }
}
