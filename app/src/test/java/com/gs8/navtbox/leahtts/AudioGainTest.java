package com.gs8.navtbox.leahtts;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import org.junit.Test;

public class AudioGainTest {
    @Test public void linearScale() {
        assertEquals(1f, AudioGain.linear(1f), 1e-6);
        assertEquals(0.1f, AudioGain.linear(0.5f), 1e-4);      // −20 дБ
        assertEquals(0.0158f, AudioGain.linear(0.1f), 1e-3);   // −36 дБ
        assertEquals(0f, AudioGain.linear(0f), 1e-6);
    }
    @Test public void applyDoesNotTouchSource() {
        byte[] src = {(byte) 0x10, (byte) 0x27, (byte) 0xf0, (byte) 0xd8};   // 10000, −10000
        byte[] out = AudioGain.apply(src, 0.1f);
        assertArrayEquals(new byte[]{(byte) 0x10, (byte) 0x27, (byte) 0xf0, (byte) 0xd8}, src);
        assertEquals(1000, (short) ((out[0] & 0xff) | (out[1] << 8)));
        assertEquals(-1000, (short) ((out[2] & 0xff) | (out[3] << 8)));
    }
    @Test public void fullGainReturnsSame() {
        byte[] src = {1, 2};
        assertSame(src, AudioGain.apply(src, 1f));
    }
}
