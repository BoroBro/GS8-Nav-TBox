package com.gs8.navtbox.leahtts;

import java.io.File;

/** Доступность голоса Leah: файл Karta читается (только ГУ, и только с правом на хранилище). */
public final class LeahProbe {
    private LeahProbe() {}

    public static final String ENGINE_PACKAGE = "com.gs8.navtbox";

    public static boolean fileReadable() {
        File f = ClipStore.find(ClipStore.KARTA_PRODUCTS);
        return f != null && f.canRead();
    }

    /** null — готово, иначе причина (для экрана статуса). */
    public static String check() { return ClipStore.get().ensureLoaded(); }
}
