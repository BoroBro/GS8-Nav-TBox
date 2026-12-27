package com.gs8.navtbox.leahtts;

/** Программное ослабление звука Leah: «громкость озвучки» NavTBox в процентах -> усиление по децибелам (100 % = 0 дБ, 10 % = −36 дБ). */
public final class AudioGain {
    private AudioGain() {}

    /** Ключ параметра speak(): громкость 0..1, которую читает сам движок (не путать с KEY_PARAM_VOLUME, который применяет система). */
    public static final String KEY_GAIN = "gs8_gain";

    /** Линейный множитель по доле громкости v (0..1): −40 дБ на полную шкалу. */
    public static float linear(float v) {
        if (v >= 1f) return 1f;
        if (v <= 0f) return 0f;
        return (float) Math.pow(10.0, -(1.0 - v) * 40.0 / 20.0);
    }

    /** Копия PCM 16 бит little-endian с применённым множителем (исходный массив, который лежит в кэше, не меняется). */
    public static byte[] apply(byte[] pcm, float g) {
        if (g >= 0.999f) return pcm;
        byte[] out = new byte[pcm.length];
        for (int i = 0; i + 1 < pcm.length; i += 2) {
            int s = (short) ((pcm[i] & 0xff) | (pcm[i + 1] << 8));
            int r = Math.round(s * g);
            out[i] = (byte) r; out[i + 1] = (byte) (r >> 8);
        }
        return out;
    }
}
