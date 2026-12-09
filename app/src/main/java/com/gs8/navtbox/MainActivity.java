package com.gs8.navtbox;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/** Тонкий интерфейс: включает режимы и показывает состояние. Вся работа — в BridgeService. */
public class MainActivity extends Activity {
    private static final int REQ_PERM = 10;

    private SharedPreferences mPrefs;
    private EditText mPeerIp;
    private TextView mStatus;
    private final Handler mUi = new Handler(Looper.getMainLooper());

    private final Runnable mTick = new Runnable() { public void run() { render(); mUi.postDelayed(this, 1000); } };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        mPrefs = getSharedPreferences(BridgeService.PREFS, MODE_PRIVATE);

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.HORIZONTAL);

        // левая колонка (~40%): кнопки и конфигурация, прокручивается
        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = 16;
        root.setPadding(pad, pad, pad, pad);
        sv.addView(root);
        outer.addView(sv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 40f));

        TextView title = new TextView(this);
        title.setText("GS8-Nav-TBox — GPS Bridge (v2.10)");
        title.setTextSize(18);
        root.addView(title);

        addBtn(root, "\u2190 Назад (свернуть, к прошлому приложению)", new View.OnClickListener() { public void onClick(View v) {
            moveTaskToBack(true);
        }});

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        mPeerIp = new EditText(this);
        mPeerIp.setHint("IP приёмника (бокса) — найдётся сам");
        mPeerIp.setSingleLine(true);
        mPeerIp.setText(mPrefs.getString(BridgeService.K_PEER, ""));
        mPeerIp.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(mPeerIp);
        Button save = new Button(this);
        save.setText("Сохранить IP");
        save.setAllCaps(false);
        save.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            mPrefs.edit().putString(BridgeService.K_PEER, mPeerIp.getText().toString().trim()).apply();
            BridgeService.PEER = mPeerIp.getText().toString().trim();
            apply(); toast("IP сохранён");
        }});
        row.addView(save);
        root.addView(row);

        addBtn(root, "ИСТОЧНИК (ГУ) → UDP: старт/стоп", new View.OnClickListener() { public void onClick(View v) {
            boolean on = !mPrefs.getBoolean(BridgeService.K_SRC, false);
            mPrefs.edit().putBoolean(BridgeService.K_SRC, on).apply();
            if (on) needPerms();
            apply(); toast(on ? "Источник включён" : "Источник выключен");
        }});
        addBtn(root, "ПРИЁМНИК (бокс) ← арбитр: старт/стоп", new View.OnClickListener() { public void onClick(View v) {
            boolean on = !mPrefs.getBoolean(BridgeService.K_SINK, false);
            mPrefs.edit().putBoolean(BridgeService.K_SINK, on).apply();
            if (on) needPerms();
            apply(); toast(on ? "Приёмник включён" : "Приёмник выключен");
        }});
        addBtn(root, "ТЕСТ: сдвиг +1 км (вкл/выкл)", new View.OnClickListener() { public void onClick(View v) {
            boolean on = !mPrefs.getBoolean(BridgeService.K_OFFSET, false);
            mPrefs.edit().putBoolean(BridgeService.K_OFFSET, on).apply();
            BridgeService.TEST_OFFSET = on;
            apply(); toast(on ? "Сдвиг +1 км ВКЛ" : "Сдвиг выкл");
        }});
        addBtn(root, "Сглаживание: выкл / мягкое / среднее / полное", new View.OnClickListener() { public void onClick(View v) {
            int lvl = (mPrefs.getInt(BridgeService.K_SMOOTH_LVL, 2) + 1) % 4;
            mPrefs.edit().putInt(BridgeService.K_SMOOTH_LVL, lvl).apply();
            BridgeService.SMOOTH_LVL = lvl;
            BridgeService.SMOOTH = lvl > 0;
            apply(); toast("Сглаживание: " + BridgeService.smoothName(lvl));
        }});
        addBtn(root, "ПЛАШКА поверх окон: вкл/выкл", new View.OnClickListener() { public void onClick(View v) {
            boolean on = !mPrefs.getBoolean(BridgeService.K_OVERLAY, false);
            if (on && !OverlayWidget.canShow(MainActivity.this)) {
                toast("Нужно разрешение «поверх других приложений»");
                askOverlayPerm();
                return;
            }
            mPrefs.edit().putBoolean(BridgeService.K_OVERLAY, on).apply();
            BridgeService.OVERLAY_ON = on;
            apply(); toast(on ? "Плашка включена — тащи пальцем" : "Плашка скрыта");
        }});
        addBtn(root, "Разрешение «поверх других приложений»", new View.OnClickListener() { public void onClick(View v) {
            askOverlayPerm();
        }});
        addBtn(root, "Настройки локации", new View.OnClickListener() { public void onClick(View v) {
            startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
        }});
        addBtn(root, "Настройки разработчика (mock-приложение)", new View.OnClickListener() { public void onClick(View v) {
            try { startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)); }
            catch (Exception e) { toast("Откройте «Для разработчиков» вручную"); }
        }});
        addBtn(root, "Батарея: снять ограничения для приложения", new View.OnClickListener() { public void onClick(View v) {
            try { startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); }
            catch (Exception e) { toast("Настройка недоступна"); }
        }});
        addBtn(root, "Доступ к уведомлениям (чтение манёвров)", new View.OnClickListener() { public void onClick(View v) {
            try { startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")); }
            catch (Exception e) { toast("Откройте: Настройки → Доступ к уведомлениям"); }
        }});
        addBtn(root, "Профиль навигатора: AUTO / YANDEX / GENERIC", new View.OnClickListener() { public void onClick(View v) {
            String cur = mPrefs.getString(BridgeService.K_NAV_PROFILE, "AUTO");
            String nxt = cur.equals("AUTO") ? "YANDEX" : cur.equals("YANDEX") ? "GENERIC" : "AUTO";
            mPrefs.edit().putString(BridgeService.K_NAV_PROFILE, nxt).apply();
            toast("Профиль навигатора: " + nxt);
            render();
        }});
        addBtn(root, "Арбитр: ГУ (как было) / BEST (больше спутников)", new View.OnClickListener() { public void onClick(View v) {
            String cur = mPrefs.getString(BridgeService.K_ARB_MODE, "HU");
            String nxt = cur.equals("HU") ? "BEST" : "HU";
            mPrefs.edit().putString(BridgeService.K_ARB_MODE, nxt).apply();
            BridgeService.ARB_MODE = nxt;
            apply();
            toast("Арбитр: " + (nxt.equals("HU") ? "ГУ-приоритет" : "BEST (по спутникам)"));
        }});
        addBtn(root, "Вывод манёвров на HUD (ГУ): вкл/выкл", new View.OnClickListener() { public void onClick(View v) {
            boolean on = !mPrefs.getBoolean(BridgeService.K_HUD, false);
            if (on && !HudOut.hasMeter(MainActivity.this)) {
                toast("Это не ГУ: MeterController не найден — вывод на HUD тут недоступен");
                return;
            }
            mPrefs.edit().putBoolean(BridgeService.K_HUD, on).apply();
            apply();
            toast(on ? "Вывод на HUD включён" : "Вывод на HUD выключен");
            render();
        }});

        addBtn(root, "Озвучка манёвров (ГУ): вкл/выкл", new View.OnClickListener() { public void onClick(View v) {
            boolean on = !mPrefs.getBoolean(BridgeService.K_TTS, false);
            mPrefs.edit().putBoolean(BridgeService.K_TTS, on).apply();
            BridgeService.TTS_ON = on;
            apply(); toast(on ? "Озвучка включена" : "Озвучка выключена"); render();
        }});
        addBtn(root, "Удержание финиша на HUD: 0/3/5/7/10/15 с", new View.OnClickListener() { public void onClick(View v) {
            int[] opt = {0,3,5,7,10,15};
            int cur = mPrefs.getInt(BridgeService.K_FINISH_HOLD_S, 7);
            int idx = 0; for (int i = 0; i < opt.length; i++) if (opt[i] == cur) { idx = i; break; }
            int nxt = opt[(idx + 1) % opt.length];
            mPrefs.edit().putInt(BridgeService.K_FINISH_HOLD_S, nxt).apply();
            BridgeService.FINISH_HOLD_S = nxt;
            apply(); toast("Удержание финиша: " + nxt + " с"); render();
        }});
        addBtn(root, "Чтение с экрана (accessibility): открыть настройку", new View.OnClickListener() { public void onClick(View v) {
            try { startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
            catch (Exception e) { toast("Откройте: Настройки → Специальные возможности"); }
        }});

        addBtn(root, "Сбор кадров экрана (диагностика): вкл/выкл", new View.OnClickListener() { public void onClick(View v) {
            boolean on = !mPrefs.getBoolean(BridgeService.K_SCAP, false);
            mPrefs.edit().putBoolean(BridgeService.K_SCAP, on).apply();
            BridgeService.SCAP_ON = on;
            apply(); toast(on ? "Сбор кадров включён (нужен accessibility на боксе)" : "Сбор кадров выключен"); render();
        }});
        addBtn(root, "Манёвры по скриншоту (CV, бокс): вкл/выкл", new View.OnClickListener() { public void onClick(View v) {
            boolean on = !mPrefs.getBoolean(BridgeService.K_SCREEN, false);
            mPrefs.edit().putBoolean(BridgeService.K_SCREEN, on).apply();
            BridgeService.SCREEN_ON = on;
            apply(); toast(on ? "CV-манёвры включены (нужен root на боксе)" : "CV-манёвры выключены"); render();
        }});
        addBtn(root, "Хост Yango (Car App) на боксе: вкл/выкл", new View.OnClickListener() { public void onClick(View v) {
            boolean on = !mPrefs.getBoolean(BridgeService.K_HOST, false);
            mPrefs.edit().putBoolean(BridgeService.K_HOST, on).apply();
            BridgeService.HOST_ON = on;
            apply(); toast(on ? "Хост Yango включён" : "Хост выключен"); render();
        }});
        addBtn(root, "Проверить root / включить wifi-adb (бокс)", new View.OnClickListener() { public void onClick(View v) {
            RootAdb.checkAndEnable(MainActivity.this);
            toast("Проверяю root… смотри статус (подтверди su на боксе)"); render();
        }});
        addBtn(root, "Показать карту Yango (хост) — управляемая", new View.OnClickListener() { public void onClick(View v) {
            if (!BridgeService.HOST_ON) { toast("Сначала включите «Хост Yango»"); return; }
            startActivity(new Intent(MainActivity.this, NavSurfaceActivity.class));
        }});
        mStatus = new TextView(this);
        mStatus.setTypeface(Typeface.MONOSPACE);
        mStatus.setTextColor(Color.parseColor("#00E676"));
        mStatus.setBackgroundColor(Color.parseColor("#101010"));
        mStatus.setPadding(pad, pad, pad, pad);
        mStatus.setTextSize(12);

        // правая колонка (~60%): лог во всю высоту, прокручивается независимо
        ScrollView logSv = new ScrollView(this);
        logSv.addView(mStatus);
        outer.addView(logSv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 60f));

        setContentView(outer);
        needPerms();
        apply();
    }

    private void addBtn(LinearLayout root, String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        root.addView(b);
    }

    /** Открывает системный экран выдачи разрешения «поверх других приложений». */
    private void askOverlayPerm() {
        if (OverlayWidget.canShow(this)) { toast("Разрешение уже есть"); return; }
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    android.net.Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try { startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)); }
            catch (Exception e2) { toast("Откройте настройку вручную: поверх других приложений"); }
        }
    }

    private void needPerms() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, REQ_PERM);
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_PERM);
    }

    /** Применить режимы: поднять сервис (он сам прочитает настройки). */
    private void apply() {
        Intent i = new Intent(this, BridgeService.class);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i);
            else startService(i);
        } catch (Exception e) { toast("Сервис: " + e); }
        render();
    }

    @Override protected void onResume() { super.onResume(); mUi.post(mTick); }
    @Override protected void onPause()  { super.onPause();  mUi.removeCallbacks(mTick); }

    private void render() {
        StringBuilder sb = new StringBuilder();
        boolean src  = mPrefs.getBoolean(BridgeService.K_SRC, false);
        boolean sink = mPrefs.getBoolean(BridgeService.K_SINK, false);
        boolean hasMeter = HudOut.hasMeter(this);
        String role;
        if (src && !sink)      role = "ЭТО ГУ · ХОСТ (UDP-источник)";
        else if (sink && !src) role = "ЭТО БОКС · ПРИЁМНИК";
        else if (src && sink)  role = "ГУ+БОКС (оба режима на одном)";
        else                   role = "РОЛЬ НЕ ОПРЕДЕЛЕНА (ничего не запущено)";
        sb.append("==============================\n");
        sb.append("  ").append(role).append('\n');
        sb.append("  железо: ").append(hasMeter ? "ГУ (есть MeterController)" : "бокс (нет MeterController)").append('\n');
        sb.append("==============================\n");
        sb.append("сервис: ").append(BridgeService.RUNNING ? "РАБОТАЕТ" : "остановлен")
          .append("   автозапуск: ").append((src || sink) ? "вкл" : "выкл").append('\n');
        if (Build.VERSION.SDK_INT >= 29) {
            boolean bg = checkSelfPermission("android.permission.ACCESS_BACKGROUND_LOCATION")
                    == PackageManager.PERMISSION_GRANTED;
            sb.append("геолокация в фоне: ").append(bg ? "разрешена ✓"
                    : "НЕТ — в фоне свой GPS не виден (дайте «Разрешать всегда»)").append('\n');
        }
        sb.append("плашка: ").append(mPrefs.getBoolean(BridgeService.K_OVERLAY, false) ? "ВКЛ" : "выкл")
          .append(OverlayWidget.canShow(this) ? "" : "  (нет разрешения!)").append('\n');
        sb.append("свои спутники: видно ").append(BridgeService.OWN_VIEW)
          .append(", в фиксе ").append(BridgeService.OWN_USED)
          .append(", C/N0 ").append(String.format(Locale.US, "%.0f", BridgeService.OWN_CN0)).append('\n');
        sb.append("арбитр: ").append(mPrefs.getString(BridgeService.K_ARB_MODE, "HU"))
          .append("   GNSS-перезапусков: ").append(BridgeService.GNSS_KICKS)
          .append("   потерь пакетов: ").append(BridgeService.PKT_LOSS)
          .append("   пересоздан приём: ").append(BridgeService.SINK_REBINDS).append('\n');
        sb.append("спутники: ГУ(фикс) ").append(BridgeService.CAR_SATS < 0 ? "?" : String.valueOf(BridgeService.CAR_SATS))
          .append(" / бокс(фикс) ").append(BridgeService.OWN_USED)
          .append(" (видно ").append(BridgeService.OWN_VIEW).append(")\n");
        sb.append("скорость: ГУ(raw) ").append(fmtSpd(BridgeService.RAW_SPD))
          .append("  эфф ").append(fmtSpd(BridgeService.CAR_SPD))
          .append("  свой ").append(fmtSpd(BridgeService.EFF_SPD))
          .append("  режим ").append(BridgeService.MOCK_ACTIVE ? "МАШИНА" : "БОКС").append('\n');
        sb.append("-- ИСТОЧНИК --\n");
        sb.append(src ? "ВКЛ" : "выкл")
          .append("  послано ").append(BridgeService.SRC_SENT)
          .append("  адресат: ").append(BridgeService.PEER.isEmpty() ? "broadcast" : BridgeService.PEER)
          .append(BridgeService.TEST_OFFSET ? "   [СДВИГ +1км]" : "").append('\n');
        sb.append("-- ПРИЁМНИК (арбитр) --\n");
        if (sink) {
            long age = (BridgeService.LAST_PKT_MS == 0) ? -1
                    : (SystemClock.elapsedRealtime() - BridgeService.LAST_PKT_MS);
            sb.append("режим: ").append(BridgeService.MOCK_ACTIVE ? ">>> MOCK (отдаём GPS машины)" : "PASS (свой GPS бокса)").append('\n');
            if (!BridgeService.MOCK_ERR.isEmpty()) sb.append("mock-ошибка: ").append(BridgeService.MOCK_ERR).append('\n');
            sb.append("причина: ").append(BridgeService.REASON).append('\n');
            sb.append("машинный фид: пакетов ").append(BridgeService.SINK_RECV)
              .append(", возраст ").append(age < 0 ? "—" : (age + " мс"))
              .append(", точн ").append(BridgeService.CAR_ACC < 0 ? "—" : (String.format(Locale.US, "%.1f", BridgeService.CAR_ACC) + " м"))
              .append(", спутн ").append(BridgeService.CAR_SATS < 0 ? "?" : String.valueOf(BridgeService.CAR_SATS)).append('\n');
            sb.append("сглаживание: ").append(BridgeService.smoothName(BridgeService.SMOOTH_LVL))
              .append(", подстановок ").append(BridgeService.INJECTED).append('\n');
            sb.append("машина: ").append(String.format(Locale.US, "%.5f, %.5f", BridgeService.CAR_LAT, BridgeService.CAR_LON)).append('\n');
        } else sb.append("выкл\n");
        sb.append("-- МАНЁВРЫ из HUR --\n");
        if (BridgeService.NAV_COUNT == 0) sb.append("пока не приходили\n");
        else {
            long nage = SystemClock.elapsedRealtime() - BridgeService.NAV_RX_MS;
            sb.append("получено ").append(BridgeService.NAV_COUNT)
              .append(", возраст ").append(nage).append(" мс\n");
            sb.append("до манёвра ").append(BridgeService.NAV_DIST).append(" м / ")
              .append(BridgeService.NAV_TIME).append(" с   тип ").append(BridgeService.NAV_EVENT)
              .append("  сторона ").append(BridgeService.NAV_SIDE)
              .append("  угол ").append(BridgeService.NAV_ANGLE).append('\n');
            sb.append("манёвр: ").append(BridgeService.NAV_ACTION).append('\n');
            sb.append("дорога: ").append(BridgeService.NAV_ROAD)
              .append("  текущая: ").append(BridgeService.NAV_CUR_ROAD).append('\n');
            sb.append("до финиша ").append(BridgeService.NAV_TOTAL_DIST).append(" м, ETA ")
              .append(BridgeService.NAV_ETA).append('\n');
        }
        if (!BridgeService.LAST_FIX.isEmpty()) sb.append("\nпоследний фикс: ").append(BridgeService.LAST_FIX);
        sb.append("\n—— CV (скриншот, бокс) ——\n");
        sb.append("CV-манёвры: ").append(mPrefs.getBoolean(BridgeService.K_SCREEN, false) ? "ВКЛ" : "выкл")
          .append("   ").append(ScreenNavReader.status).append('\n');
        if (ScreenNavReader.isRunning())
            sb.append("кадров ").append(ScreenNavReader.frames)
              .append(", разбор ").append(ScreenNavReader.lastProcMs).append(" мс")
              .append(ScreenNavReader.lastLimit.equals("?") ? "" : "  лимит(карта) " + ScreenNavReader.lastLimit)
              .append('\n');
        sb.append("\n—— МАНЁВРЫ -> HUD ——\n");
        sb.append("MeterController (это ГУ): ").append(HudOut.hasMeter(this) ? "есть ✓" : "нет (это бокс)").append('\n');
        sb.append("вывод на HUD: ").append(mPrefs.getBoolean(BridgeService.K_HUD, false) ? "ВКЛ" : "выкл")
          .append("   ").append(HudOut.available ? "MapBus ✓" : HudOut.status).append('\n');
        sb.append("манёвров: послано ").append(BridgeService.BNAV_TX)
          .append("  принято ").append(BridgeService.BNAV_RX_CNT).append('\n');
        if (BridgeService.BNAV_MS != 0) {
            long a = (SystemClock.elapsedRealtime() - BridgeService.BNAV_MS) / 1000;
            sb.append("последний принятый: tbt=").append(BridgeService.BNAV_TBT)
              .append(" ").append(BridgeService.BNAV_DIST).append("м  до цели ")
              .append(BridgeService.BNAV_DEST).append("м  (").append(a).append(" c назад)\n");
        }
        if (HudOut.available) sb.append("HudOut: ").append(HudOut.status).append('\n');
        if (mPrefs.getBoolean(BridgeService.K_HUD, false)) {
            sb.append("штатная навигация: ").append(StockNavGuard.bound ? "под наблюдением" : "не привязан")
              .append(", подавлена ").append(StockNavGuard.stopped).append(" раз\n");
        }

        sb.append("\n—— МАНЁВРЫ ИЗ УВЕДОМЛЕНИЯ (бокс) ——\n");
        sb.append("профиль: ").append(mPrefs.getString(BridgeService.K_NAV_PROFILE, "AUTO"))
          .append("   слушатель: ").append(NavNotificationListener.connected ? "подключён ✓" : "нет доступа")
          .append('\n');
        sb.append("пакет: ").append(NavNotificationListener.lastPackage)
          .append("   событий: ").append(NavNotificationListener.count).append('\n');
        NavParsers.NavManeuver nm = NavNotificationListener.last;
        if (nm != null) {
            long age = NavNotificationListener.lastMs == 0 ? -1
                    : (System.currentTimeMillis() - NavNotificationListener.lastMs) / 1000;
            sb.append("манёвр: ").append(nm.toString()).append('\n');
            sb.append("возраст: ").append(age < 0 ? "—" : (age + " c")).append('\n');
        } else {
            sb.append("манёвров пока не приходило\n");
        }
        if (!NavNotificationListener.lastRawDump.isEmpty()) {
            sb.append("-- сырой дамп --\n").append(NavNotificationListener.lastRawDump).append('\n');
        }

        sb.append("\n—— МАНЁВРЫ С ЭКРАНА (accessibility, бокс) ——\n");
        sb.append("сервис: ").append(NavAccessibilityReader.connected ? "подключён ✓" : "выкл (вкл. в спец.возможностях)")
          .append("   событий: ").append(NavAccessibilityReader.count).append('\n');
        NavParsers.NavManeuver am = NavAccessibilityReader.last;
        if (am != null) {
            long aage = NavAccessibilityReader.lastMs == 0 ? -1
                    : (System.currentTimeMillis() - NavAccessibilityReader.lastMs) / 1000;
            sb.append("пакет: ").append(NavAccessibilityReader.lastPackage)
              .append("   узлов: ").append(NavAccessibilityReader.lastNodes)
              .append("   возраст: ").append(aage < 0 ? "—" : (aage + " c")).append('\n');
            sb.append("манёвр: ").append(am.toString()).append('\n');
            sb.append("-- дерево узлов (канвас/вьюхи) --\n")
              .append(NavAccessibilityReader.lastTreeDump).append('\n');
        } else {
            sb.append("карточка ещё не прочитана\n");
        }

        sb.append("\n—— СБОР КАДРОВ ЭКРАНА (диагностика) ——\n");
        sb.append("режим: ").append(mPrefs.getBoolean(BridgeService.K_SCAP, false) ? "ВКЛ" : "выкл")
          .append("   захват: ").append(android.os.Build.VERSION.SDK_INT >= 30 ? "доступен" : "нужен A11+").append('\n');
        sb.append("кадров снято: ").append(NavAccessibilityReader.capOk)
          .append("   ошибок: ").append(NavAccessibilityReader.capErr)
          .append("   посл.: ").append(NavAccessibilityReader.capLast).append('\n');
        sb.append("отправлено (бокс): ").append(BridgeService.FRAMES_SENT)
          .append("   принято (ГУ): ").append(BridgeService.FRAMES_RECV).append('\n');
        if (!BridgeService.FRAMES_DIR.isEmpty()) sb.append("папка (ГУ): ").append(BridgeService.FRAMES_DIR).append('\n');
        if (!BridgeService.SCAP_ERR.isEmpty()) sb.append("ошибка канала: ").append(BridgeService.SCAP_ERR).append('\n');

        sb.append("\n—— ОЗВУЧКА / ФИНИШ ——\n");
        sb.append("озвучка: ").append(mPrefs.getBoolean(BridgeService.K_TTS, false) ? "ВКЛ" : "выкл")
          .append("   TTS: ").append(TtsAnnouncer.status).append('\n');
        sb.append("удержание финиша: ").append(mPrefs.getInt(BridgeService.K_FINISH_HOLD_S, 7)).append(" с\n");

        sb.append("\n—— ХОСТ YANGO (Car App, бокс) ——\n");
        sb.append("режим: ").append(mPrefs.getBoolean(BridgeService.K_HOST, false) ? "ВКЛ" : "выкл")
          .append("   пакет: ").append(YangoHost.pkg.isEmpty() ? "—" : YangoHost.pkg).append('\n');
        sb.append("состояние: ").append(YangoHost.state).append('\n');
        sb.append("бинд: ").append(YangoHost.bound ? "да" : "нет")
          .append("   рукопожатие: ").append(YangoHost.handshakeOk ? "ок" : "нет")
          .append("   навигация: ").append(YangoHost.navStarted ? "идёт" : "нет").append('\n');
        sb.append("TEMPLATE_RENDERER у нас: ").append(YangoHost.permHeld ? "есть" : "НЕТ").append('\n');
        sb.append("Trip получено: ").append(YangoHost.tripCount).append('\n');
        if (!YangoHost.lastErr.isEmpty()) sb.append("ошибка: ").append(YangoHost.lastErr).append('\n');
        sb.append("последний Trip:\n").append(YangoHost.lastTripText).append('\n');

        sb.append("\n—— ДИАГ-КАНАЛ / ROOT ——\n");
        sb.append("diag принято: ").append(BridgeService.DIAG_RX_CNT);
        if (BridgeService.DIAG_RX_MS != 0) sb.append("  (").append((SystemClock.elapsedRealtime() - BridgeService.DIAG_RX_MS) / 1000).append(" c назад)");
        sb.append('\n');
        if (!BridgeService.DIAG_FILE.isEmpty()) sb.append("файл: ").append(BridgeService.DIAG_FILE).append('\n');
        sb.append("root/adb:\n").append(RootAdb.status).append('\n');

        mStatus.setText(sb.toString());
    }

    private static String fmtSpd(float v) {
        return v < 0 ? "—" : String.format(Locale.US, "%.0f км/ч", v * 3.6f);
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
}
