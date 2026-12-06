package com.gs8.navtbox;

import android.content.Context;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.Enumeration;

/**
 * Проверка root и включение wifi-adb на устройстве (для бокса, где нет штатного adb).
 * Запускается кнопкой пользователя. Если есть su — поднимает adbd на tcp:5555, чтобы ПК
 * мог подключиться напрямую. Всё только по явному действию пользователя.
 */
public final class RootAdb {
    public static final String TAG = "GS8RootAdb";
    public static volatile String status = "(не проверялось)";
    public static volatile boolean busy = false;

    private RootAdb() {}

    public static void checkAndEnable(final Context ctx) {
        if (busy) return;
        busy = true;
        status = "проверяю…";
        new Thread(new Runnable() { public void run() {
            StringBuilder sb = new StringBuilder();
            try {
                String ips = wlanIps();
                sb.append("IP устройства: ").append(ips).append('\n');

                String id = run(new String[]{"su", "-c", "id"}, 8000);
                boolean root = id != null && id.contains("uid=0");
                sb.append("root (su): ").append(root ? "ЕСТЬ" : "нет").append('\n');

                if (root) {
                    String r = run(new String[]{"su", "-c",
                        "setprop service.adb.tcp.port 5555; setprop persist.adb.tcp.port 5555; stop adbd; start adbd; echo OK"}, 10000);
                    sb.append("включение wifi-adb: ").append(r == null ? "ошибка" : r.trim()).append('\n');
                    String port = run(new String[]{"getprop", "service.adb.tcp.port"}, 4000);
                    sb.append("adb tcp port: ").append(port == null ? "?" : port.trim()).append('\n');
                    sb.append("→ подключайся: adb connect <IP>:5555, затем «Разрешить» на экране").append('\n');
                } else {
                    sb.append("Без root wifi-adb из приложения не включить.\n");
                    sb.append("Вариант: вручную Настройки → Для разработчиков → Отладка по Wi-Fi.\n");
                }
            } catch (Throwable t) {
                sb.append("ошибка: ").append(t).append('\n');
            }
            status = sb.toString();
            Dbg.log(TAG, status.replace('\n', '|'));
            busy = false;
        }}, "navtbox-rootadb").start();
    }

    private static String run(String[] cmd, long timeoutMs) {
        Process p = null;
        try {
            p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            final Process fp = p;
            final StringBuilder o = new StringBuilder();
            Thread reader = new Thread(new Runnable() { public void run() {
                try {
                    BufferedReader r = new BufferedReader(new InputStreamReader(fp.getInputStream()));
                    String l; while ((l = r.readLine()) != null) o.append(l).append('\n');
                } catch (Throwable ignore) {}
            }});
            reader.start();
            p.waitFor();
            reader.join(timeoutMs);
            return o.toString();
        } catch (Throwable t) {
            return "exec err: " + t;
        } finally { if (p != null) try { p.destroy(); } catch (Throwable ignore) {} }
    }

    private static String wlanIps() {
        StringBuilder sb = new StringBuilder();
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            for (NetworkInterface ni : Collections.list(ifs)) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a.isLoopbackAddress() || a.getHostAddress().contains(":")) continue;
                    if (sb.length() > 0) sb.append(", ");
                    sb.append(ni.getName()).append('=').append(a.getHostAddress());
                }
            }
        } catch (Throwable t) { return "?"; }
        return sb.length() == 0 ? "?" : sb.toString();
    }
}
