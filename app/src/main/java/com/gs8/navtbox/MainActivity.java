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
    private EditText mCanRaw;
    private LinearLayout mGuBox, mBoxBox, mCommonBox;
    private TextView mStatus;
    private TextView mHookStatus;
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
        title.setText("GS8-Nav-TBox — GPS Bridge (v" + appVersion() + ")");
        title.setTextSize(18);
        root.addView(title);

        addBtn(root, "\u2190 Назад (свернуть, к прошлому приложению)", new View.OnClickListener() { public void onClick(View v) {
            moveTaskToBack(true);
        }});

        // переключатель вкладок: ГУ / Бокс / Общие (Task #15)
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        final Button tabGu = new Button(this), tabBox = new Button(this), tabCommon = new Button(this);
        tabGu.setText("ГУ"); tabBox.setText("Бокс"); tabCommon.setText("Общие");
        tabGu.setAllCaps(false); tabBox.setAllCaps(false); tabCommon.setAllCaps(false);
        for (Button tb : new Button[]{tabGu, tabBox, tabCommon})
            tb.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tabs.addView(tabGu); tabs.addView(tabBox); tabs.addView(tabCommon);
        root.addView(tabs);

        final LinearLayout guBox = new LinearLayout(this);
        final LinearLayout boxBox = new LinearLayout(this);
        final LinearLayout commonBox = new LinearLayout(this);
        guBox.setOrientation(LinearLayout.VERTICAL);
        boxBox.setOrientation(LinearLayout.VERTICAL);
        commonBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(guBox); root.addView(boxBox); root.addView(commonBox);
        mGuBox = guBox; mBoxBox = boxBox; mCommonBox = commonBox;
        tabGu.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showTab("GU"); }});
        tabBox.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showTab("BOX"); }});
        tabCommon.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showTab("COMMON"); }});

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
        commonBox.addView(row);

        addBtn(guBox, "ИСТОЧНИК (ГУ) → UDP: старт/стоп", new View.OnClickListener() { public void onClick(View v) {
            if (!HudOut.hasMeter(MainActivity.this)) {
                mPrefs.edit().putBoolean(BridgeService.K_SRC, false).apply();
                apply(); toast("Это железо — БОКС, источник GPS доступен только на ГУ. Отключено.");
                return;
            }
            boolean on = !mPrefs.getBoolean(BridgeService.K_SRC, false);
            mPrefs.edit().putBoolean(BridgeService.K_SRC, on).apply();
            if (on) needPerms();
            apply(); toast(on ? "Источник включён" : "Источник выключен");
        }});
        addBtn(boxBox, "ПРИЁМНИК (бокс) ← арбитр: старт/стоп", new View.OnClickListener() { public void onClick(View v) {
            if (HudOut.hasMeter(MainActivity.this)) {
                mPrefs.edit().putBoolean(BridgeService.K_SINK, false).apply();
                apply(); toast("Это железо — ГУ, приёмник/арбитр доступен только на боксе. Отключено.");
                return;
            }
            boolean on = !mPrefs.getBoolean(BridgeService.K_SINK, false);
            mPrefs.edit().putBoolean(BridgeService.K_SINK, on).apply();
            if (on) needPerms();
            apply(); toast(on ? "Приёмник включён" : "Приёмник выключен");
        }});
        addBtn(boxBox, "ТЕСТ: сдвиг +1 км (вкл/выкл)", new View.OnClickListener() { public void onClick(View v) {
            boolean on = !mPrefs.getBoolean(BridgeService.K_OFFSET, false);
            mPrefs.edit().putBoolean(BridgeService.K_OFFSET, on).apply();
            BridgeService.TEST_OFFSET = on;
            apply(); toast(on ? "Сдвиг +1 км ВКЛ" : "Сдвиг выкл");
        }});
        addBtn(boxBox, "Поправка скорости (бокс), км/ч: -5 … +10", new View.OnClickListener() { public void onClick(View v) {
            int cur = mPrefs.getInt(BridgeService.K_SPD_CORR, 0);
            int next = cur >= 10 ? -5 : cur + 1;
            mPrefs.edit().putInt(BridgeService.K_SPD_CORR, next).apply();
            BridgeService.SPD_CORR_KMH = next;
            toast("Поправка скорости: " + (next > 0 ? "+" : "") + next + " км/ч"); render();
        }});
        addBtn(boxBox, "Сглаживание: выкл / мягкое / среднее / полное", new View.OnClickListener() { public void onClick(View v) {
            int lvl = (mPrefs.getInt(BridgeService.K_SMOOTH_LVL, 2) + 1) % 4;
            mPrefs.edit().putInt(BridgeService.K_SMOOTH_LVL, lvl).apply();
            BridgeService.SMOOTH_LVL = lvl;
            BridgeService.SMOOTH = lvl > 0;
            apply(); toast("Сглаживание: " + BridgeService.smoothName(lvl));
        }});
        addBtn(commonBox, "ПЛАШКА поверх окон: вкл/выкл", new View.OnClickListener() { public void onClick(View v) {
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
        addBtn(commonBox, "Разрешение «поверх других приложений»", new View.OnClickListener() { public void onClick(View v) {
            askOverlayPerm();
        }});
        addBtn(commonBox, "Настройки локации", new View.OnClickListener() { public void onClick(View v) {
            startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
        }});
        addBtn(commonBox, "Настройки разработчика (mock-приложение)", new View.OnClickListener() { public void onClick(View v) {
            try { startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)); }
            catch (Exception e) { toast("Откройте «Для разработчиков» вручную"); }
        }});
        addBtn(commonBox, "Батарея: снять ограничения для приложения", new View.OnClickListener() { public void onClick(View v) {
            try { startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); }
            catch (Exception e) { toast("Настройка недоступна"); }
        }});
        addBtn(boxBox, "Доступ к уведомлениям (чтение манёвров)", new View.OnClickListener() { public void onClick(View v) {
            try { startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")); }
            catch (Exception e) { toast("Откройте: Настройки → Доступ к уведомлениям"); }
        }});
        TextView strelkaHint = new TextView(this);
        strelkaHint.setText("Стрелка не видит скорость? Включите в ней галочку «Внешний GPS» (она отбрасывает mock-координаты и скорость, пока опция выключена).");
        strelkaHint.setTextSize(13);
        boxBox.addView(strelkaHint);
        addBtn(boxBox, "Стрелка: как включить «Внешний GPS»", new View.OnClickListener() { public void onClick(View v) {
            new android.app.AlertDialog.Builder(MainActivity.this)
                .setTitle("Стрелка и скорость от машины")
                .setMessage("Стрелка игнорирует локации от mock-провайдера (так подаётся GPS машины), поэтому скорость в ней не показывается — видны прочерки.\n\n"
                    + "Решение: в Стрелке откройте «Другие устройства» и включите «Внешний GPS», затем перезапустите службу Стрелки.\n\n"
                    + "Если такой галочки в списке нет, она скрыта: её нужно один раз включить через настройки Стрелки (ключ settings_Mock=1, нужен root).")
                .setPositiveButton("Открыть Стрелку", new android.content.DialogInterface.OnClickListener() { public void onClick(android.content.DialogInterface d, int w) {
                    Intent li = getPackageManager().getLaunchIntentForPackage("com.ivolk.StrelkaGPS");
                    if (li != null) startActivity(li); else toast("Стрелка не установлена");
                }})
                .setNegativeButton("Закрыть", null)
                .show();
        }});
        addBtn(boxBox, "Профиль навигатора: AUTO / YANDEX / GENERIC", new View.OnClickListener() { public void onClick(View v) {
            String cur = mPrefs.getString(BridgeService.K_NAV_PROFILE, "AUTO");
            String nxt = cur.equals("AUTO") ? "YANDEX" : cur.equals("YANDEX") ? "GENERIC" : "AUTO";
            mPrefs.edit().putString(BridgeService.K_NAV_PROFILE, nxt).apply();
            toast("Профиль навигатора: " + nxt);
            render();
        }});
        mHookStatus = new TextView(this);
        mHookStatus.setTextSize(16);
        mHookStatus.setPadding(0, 8, 0, 8);
        boxBox.addView(mHookStatus);
        updateHookStatus();
        addBtn(boxBox, "Yango: скрыть mock (хук Vector/LSPosed) — инструкция", new View.OnClickListener() { public void onClick(View v) {
            boolean act = hookAlive();
            new android.app.AlertDialog.Builder(MainActivity.this)
                .setTitle("Скрытие mock от Yango")
                .setMessage("Состояние: " + (act ? "хук АКТИВЕН" : "хук НЕ активен")
                    + "\n\nБез него Yango через несколько секунд отбрасывает mock-локации и показывает 0 или скорость от вышки."
                    + "\n\nКак включить (бокс с root, Vector/LSPosed):\n1) Откройте Vector → Модули → «GS8 Nav TBox» → включить."
                    + "\n2) В области действия отметьте только Yango (com.yango.maps.android)."
                    + "\n3) Закройте Yango (остановить) и откройте снова: через несколько секунд статус станет «АКТИВЕН»."
                    + "\n\nВыключается там же. Значения координат и скорости хук не меняет, только флаг mock внутри Yango.")
                .setPositiveButton("OK", null).show();
        }});
        addBtn(boxBox, "Держать mock всегда (Yango): вкл/выкл", new View.OnClickListener() { public void onClick(View v) {
            boolean on = !mPrefs.getBoolean(BridgeService.K_MOCK_STICKY, false);
            mPrefs.edit().putBoolean(BridgeService.K_MOCK_STICKY, on).apply();
            BridgeService.MOCK_STICKY = on;
            toast(on ? "Mock держим всегда: при сбое фида ГУ не откатываемся на сотовые вышки"
                     : "Mock снимается при потере или плохом фиде ГУ (как раньше)");
        }});
        addBtn(boxBox, "Источник координат и скорости: Авто / Только ГУ / Только бокс", new View.OnClickListener() { public void onClick(View v) {
            String cur = mPrefs.getString(BridgeService.K_SRC_MODE, "AUTO");
            String nxt = cur.equals("AUTO") ? "CAR" : cur.equals("CAR") ? "BOX" : "AUTO";
            mPrefs.edit().putString(BridgeService.K_SRC_MODE, nxt).apply();
            BridgeService.SRC_MODE = nxt;
            apply();
            toast(nxt.equals("AUTO") ? "Авто: сам выбирает ГУ или бокс (см. «Арбитр»)"
                : nxt.equals("CAR") ? "Только ГУ (машина): без возврата на GPS бокса"
                : "Только бокс: свой GPS бокса, данные ГУ не подставляются");
            render();
        }});
        addBtn(boxBox, "Арбитр для режима Авто: ГУ-приоритет / BEST (больше спутников)", new View.OnClickListener() { public void onClick(View v) {
            String cur = mPrefs.getString(BridgeService.K_ARB_MODE, "HU");
            String nxt = cur.equals("HU") ? "BEST" : "HU";
            mPrefs.edit().putString(BridgeService.K_ARB_MODE, nxt).apply();
            BridgeService.ARB_MODE = nxt;
            apply();
            toast("Арбитр: " + (nxt.equals("HU") ? "ГУ-приоритет" : "BEST (по спутникам)"));
        }});
        addBtn(guBox, "Вывод манёвров на HUD (ГУ): вкл/выкл", new View.OnClickListener() { public void onClick(View v) {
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
        // Поправка дистанции HUD: удобный степпер «−10 / значение / +10» (берётся при входе в последние 200 м)
        TextView ofsTitle = new TextView(this);
        ofsTitle.setText("Поправка дистанции HUD, м (при входе в последние 200 м: Yango 200 − 30 = 170):");
        guBox.addView(ofsTitle);
        LinearLayout ofsRow = new LinearLayout(this);
        ofsRow.setOrientation(LinearLayout.HORIZONTAL);
        final TextView ofsVal = new TextView(this);
        ofsVal.setTextSize(20); ofsVal.setGravity(android.view.Gravity.CENTER);
        ofsVal.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final int[] ofs = { mPrefs.getInt(BridgeService.K_DIST_OFS, 0) };
        ofsVal.setText((ofs[0] > 0 ? "+" : "") + ofs[0] + " м");
        View.OnClickListener ofsStep = new View.OnClickListener() { public void onClick(View v) {
            int d = "minus".equals(v.getTag()) ? -10 : 10;
            ofs[0] = Math.max(-150, Math.min(100, ofs[0] + d));
            mPrefs.edit().putInt(BridgeService.K_DIST_OFS, ofs[0]).apply();
            BridgeService.HUD_DIST_OFS = ofs[0];
            ofsVal.setText((ofs[0] > 0 ? "+" : "") + ofs[0] + " м");
            render();
        }};
        Button ofsMinus = new Button(this); ofsMinus.setText("−10"); ofsMinus.setTag("minus"); ofsMinus.setOnClickListener(ofsStep);
        Button ofsPlus = new Button(this); ofsPlus.setText("+10"); ofsPlus.setTag("plus"); ofsPlus.setOnClickListener(ofsStep);
        ofsRow.addView(ofsMinus); ofsRow.addView(ofsVal); ofsRow.addView(ofsPlus);
        guBox.addView(ofsRow);
        addBtn(guBox, "Ближний режим: считать дистанцию до манёвра самим — вкл/выкл", new View.OnClickListener() { public void onClick(View v) {
            boolean on = !mPrefs.getBoolean(BridgeService.K_NEAR_ON, true);
            mPrefs.edit().putBoolean(BridgeService.K_NEAR_ON, on).apply();
            BridgeService.NEAR_ON = on;
            toast(on ? "Ближний режим включён" : "Ближний режим выключен: на HUD дистанция Yango как есть");
            render();
        }});
        TextView thrTitle = new TextView(this);
        thrTitle.setText("Включать ближний режим, когда до манёвра меньше, м (50–350, шаг 50):");
        guBox.addView(thrTitle);
        LinearLayout thrRow = new LinearLayout(this);
        thrRow.setOrientation(LinearLayout.HORIZONTAL);
        final TextView thrVal = new TextView(this);
        thrVal.setTextSize(20); thrVal.setGravity(android.view.Gravity.CENTER);
        thrVal.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final int[] thr = { Math.max(50, Math.min(350, mPrefs.getInt(BridgeService.K_NEAR_THR, 200))) };
        thrVal.setText(thr[0] + " м");
        View.OnClickListener thrStep = new View.OnClickListener() { public void onClick(View v) {
            int d = "minus".equals(v.getTag()) ? -50 : 50;
            thr[0] = Math.max(50, Math.min(350, thr[0] + d));
            mPrefs.edit().putInt(BridgeService.K_NEAR_THR, thr[0]).apply();
            BridgeService.NEAR_THR_M = thr[0];
            thrVal.setText(thr[0] + " м");
            render();
        }};
        Button thrMinus = new Button(this); thrMinus.setText("−50"); thrMinus.setTag("minus"); thrMinus.setOnClickListener(thrStep);
        Button thrPlus = new Button(this); thrPlus.setText("+50"); thrPlus.setTag("plus"); thrPlus.setOnClickListener(thrStep);
        thrRow.addView(thrMinus); thrRow.addView(thrVal); thrRow.addView(thrPlus);
        guBox.addView(thrRow);
        // Коэффициент расчёта в ближнем режиме: приборка завышает скорость, поэтому дистанция «кончается» раньше
        TextView coefTitle = new TextView(this);
        coefTitle.setText("Коэффициент пути ближнего режима, % (−6: считать на 6% меньше пройденного):");
        guBox.addView(coefTitle);
        LinearLayout coefRow = new LinearLayout(this);
        coefRow.setOrientation(LinearLayout.HORIZONTAL);
        final TextView coefVal = new TextView(this);
        coefVal.setTextSize(20); coefVal.setGravity(android.view.Gravity.CENTER);
        coefVal.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final int[] coef = { mPrefs.getInt(BridgeService.K_NEAR_COEF, 0) };
        coefVal.setText((coef[0] > 0 ? "+" : "") + coef[0] + " %");
        View.OnClickListener coefStep = new View.OnClickListener() { public void onClick(View v) {
            int d = "minus".equals(v.getTag()) ? -1 : 1;
            coef[0] = Math.max(-30, Math.min(30, coef[0] + d));
            mPrefs.edit().putInt(BridgeService.K_NEAR_COEF, coef[0]).apply();
            BridgeService.NEAR_COEF_PCT = coef[0];
            coefVal.setText((coef[0] > 0 ? "+" : "") + coef[0] + " %");
            render();
        }};
        Button coefMinus = new Button(this); coefMinus.setText("−1%"); coefMinus.setTag("minus"); coefMinus.setOnClickListener(coefStep);
        Button coefPlus = new Button(this); coefPlus.setText("+1%"); coefPlus.setTag("plus"); coefPlus.setOnClickListener(coefStep);
        coefRow.addView(coefMinus); coefRow.addView(coefVal); coefRow.addView(coefPlus);
        guBox.addView(coefRow);
        addBtn(guBox, "ТЕСТ шкалы дистанции HUD: следующая пара (unit,val)", new View.OnClickListener() { public void onClick(View v) {
            // таблица (единицы, значение): смотрите, что показывает HUD/приборка, и сообщайте
            // как у штатной «Карты» (MapProcessor): км-режим (unit=2) принимает СЫРЫЕ МЕТРЫ; затем варианты м/10
            final int[][] t = {{2,1400},{2,2300},{2,2400},{2,3000},{2,6000},{2,12000},{2,23000},
                               {2,140},{2,230},{2,300},{2,600},{2,1200},{1,100},{1,50}};
            if (mTestHud == null) { mTestHud = new HudOut(); mTestHud.init(MainActivity.this); }
            int[] p = t[mTestIdx % t.length]; mTestIdx++;
            String r = mTestHud.testDist(p[0], p[1]);
            toast(r); mStatus.append("\n" + r);
        }});
        addBtn(guBox, "Скорость (ГУ): GPS / Авто(CAN)", new View.OnClickListener() { public void onClick(View v) {
            String cur = mPrefs.getString(BridgeService.K_SPEED_SOURCE, "GPS");
            String nxt = cur.equals("GPS") ? "AUTO_CAN" : "GPS";
            if (nxt.equals("AUTO_CAN") && !CanBridge.hasCanService(MainActivity.this)) {
                toast("Это не ГУ: ZHCanService не найден — CAN-скорость тут недоступна");
                return;
            }
            mPrefs.edit().putString(BridgeService.K_SPEED_SOURCE, nxt).apply();
            apply();
            toast("Источник скорости: " + nxt);
            render();
        }});
        {
            LinearLayout canRow = new LinearLayout(this);
            canRow.setOrientation(LinearLayout.HORIZONTAL);
            mCanRaw = new EditText(this);
            mCanRaw.setHint("raw 0..31 (TSR_SpdLimit)");
            mCanRaw.setSingleLine(true);
            mCanRaw.setText("0");
            mCanRaw.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            canRow.addView(mCanRaw);
            Button minus = new Button(this);
            minus.setText("-1"); minus.setAllCaps(false);
            minus.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                mCanRaw.setText(String.valueOf(parseIntOr(mCanRaw.getText().toString(), 0) - 1));
            }});
            canRow.addView(minus);
            Button plus = new Button(this);
            plus.setText("+1"); plus.setAllCaps(false);
            plus.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                mCanRaw.setText(String.valueOf(parseIntOr(mCanRaw.getText().toString(), 0) + 1));
            }});
            canRow.addView(plus);
            guBox.addView(canRow);
        }
        addBtn(guBox, "ДИАГНОСТИКА CAN: записать TSR_SpdLimit = значение выше", new View.OnClickListener() { public void onClick(View v) {
            if (!CanBridge.hasCanService(MainActivity.this)) {
                toast("Это не ГУ: ZHCanService не найден"); return;
            }
            int n = parseIntOr(mCanRaw.getText().toString(), 0);
            boolean ok = BridgeService.CAN.setTsrSpeedLimitRaw(MainActivity.this, n);
            toast((ok ? "Отправлено: " : "Ошибка: ") + BridgeService.CAN.lastTxStatus);
            render();
        }});
        addBtn(guBox, "ДИАГНОСТИКА CAN: включить TSR (мастер-тумблер 531)", new View.OnClickListener() { public void onClick(View v) {
            if (!CanBridge.hasCanService(MainActivity.this)) {
                toast("Это не ГУ: ZHCanService не найден"); return;
            }
            boolean ok = BridgeService.CAN.setTsrSwitch(MainActivity.this, 1);
            toast((ok ? "TSR включён: " : "Ошибка: ") + BridgeService.CAN.lastTxStatus);
            render();
        }});
        addBtn(guBox, "ДИАГНОСТИКА CAN: полный пакет (TSR+zone+type+unit+значение выше)", new View.OnClickListener() { public void onClick(View v) {
            if (!CanBridge.hasCanService(MainActivity.this)) {
                toast("Это не ГУ: ZHCanService не найден"); return;
            }
            int n = parseIntOr(mCanRaw.getText().toString(), 0);
            boolean ok = BridgeService.CAN.setTsrSpeedLimitFull(MainActivity.this, n, 0, 0, 0);
            toast((ok ? "Пакет отправлен: " : "Ошибка: ") + BridgeService.CAN.lastTxStatus);
            render();
        }});

        addBtn(guBox, "Озвучка манёвров (ГУ): вкл/выкл", new View.OnClickListener() { public void onClick(View v) {
            boolean on = !mPrefs.getBoolean(BridgeService.K_TTS, false);
            mPrefs.edit().putBoolean(BridgeService.K_TTS, on).apply();
            BridgeService.TTS_ON = on;
            apply(); toast(on ? "Озвучка включена" : "Озвучка выключена"); render();
        }});
        addBtn(guBox, "Удержание финиша на HUD: 0/3/5/7/10/15 с", new View.OnClickListener() { public void onClick(View v) {
            int[] opt = {0,3,5,7,10,15};
            int cur = mPrefs.getInt(BridgeService.K_FINISH_HOLD_S, 7);
            int idx = 0; for (int i = 0; i < opt.length; i++) if (opt[i] == cur) { idx = i; break; }
            int nxt = opt[(idx + 1) % opt.length];
            mPrefs.edit().putInt(BridgeService.K_FINISH_HOLD_S, nxt).apply();
            BridgeService.FINISH_HOLD_S = nxt;
            apply(); toast("Удержание финиша: " + nxt + " с"); render();
        }});
        addBtn(boxBox, "Чтение с экрана (accessibility): открыть настройку", new View.OnClickListener() { public void onClick(View v) {
            try { startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
            catch (Exception e) { toast("Откройте: Настройки → Специальные возможности"); }
        }});

        addBtn(boxBox, "Сбор кадров экрана (диагностика): вкл/выкл", new View.OnClickListener() { public void onClick(View v) {
            boolean on = !mPrefs.getBoolean(BridgeService.K_SCAP, false);
            mPrefs.edit().putBoolean(BridgeService.K_SCAP, on).apply();
            BridgeService.SCAP_ON = on;
            apply(); toast(on ? "Сбор кадров включён (нужен accessibility на боксе)" : "Сбор кадров выключен"); render();
        }});
        addBtn(boxBox, "Манёвры по скриншоту (CV, бокс): вкл/выкл", new View.OnClickListener() { public void onClick(View v) {
            boolean on = !mPrefs.getBoolean(BridgeService.K_SCREEN, false);
            mPrefs.edit().putBoolean(BridgeService.K_SCREEN, on).apply();
            BridgeService.SCREEN_ON = on;
            apply(); toast(on ? "CV-манёвры включены (нужен root на боксе)" : "CV-манёвры выключены"); render();
        }});
        addBtn(boxBox, "Хост Yango (Car App) на боксе: вкл/выкл", new View.OnClickListener() { public void onClick(View v) {
            boolean on = !mPrefs.getBoolean(BridgeService.K_HOST, false);
            mPrefs.edit().putBoolean(BridgeService.K_HOST, on).apply();
            BridgeService.HOST_ON = on;
            apply(); toast(on ? "Хост Yango включён" : "Хост выключен"); render();
        }});
        addBtn(boxBox, "Показать карту Yango (хост) — управляемая", new View.OnClickListener() { public void onClick(View v) {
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
        showTab(HudOut.hasMeter(this) ? "GU" : "BOX");
        needPerms();
        apply();
    }

    /** Task #15: показать одну из трёх вкладок настроек, остальные скрыть. */
    private void showTab(String which) {
        if (mGuBox == null) return;
        mGuBox.setVisibility("GU".equals(which) ? View.VISIBLE : View.GONE);
        mBoxBox.setVisibility("BOX".equals(which) ? View.VISIBLE : View.GONE);
        mCommonBox.setVisibility("COMMON".equals(which) ? View.VISIBLE : View.GONE);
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

    private boolean hookAlive() {
        long t = BridgeService.HOOK_SEEN_MS;
        return t > 0 && System.currentTimeMillis() - t < 20000;
    }

    private void updateHookStatus() {
        if (mHookStatus == null) return;
        if (hookAlive()) {
            mHookStatus.setText("Хук скрытия mock в Yango: АКТИВЕН ✓");
            mHookStatus.setTextColor(0xFF2E7D32);
        } else {
            mHookStatus.setText("Хук скрытия mock в Yango: НЕ подтверждён (включите модуль в Vector и откройте Yango)");
            mHookStatus.setTextColor(0xFFC62828);
        }
    }

    private void render() {
        updateHookStatus();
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
        sb.append("источник: ").append(mPrefs.getString(BridgeService.K_SRC_MODE, "AUTO")).append("   ");
        sb.append("арбитр (в Авто): ").append(mPrefs.getString(BridgeService.K_ARB_MODE, "HU"))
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
            sb.append("поправка скорости: ").append(BridgeService.SPD_CORR_KMH).append(" км/ч\n");
            sb.append("коэффициент пути ближнего режима: ").append(BridgeService.NEAR_COEF_PCT).append(" %\n");
            sb.append("поправка дистанции HUD: ").append(BridgeService.HUD_DIST_OFS).append(" м\n");
            sb.append("ближний режим: ").append(BridgeService.NEAR_ON ? "вкл" : "выкл").append(", порог ").append(BridgeService.NEAR_THR_M).append(" м; ").append(BridgeService.NEAR_DBG).append('\n');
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

        sb.append("\n—— CAN (ГУ) ——\n");
        sb.append("ZHCanService: ").append(CanBridge.hasCanService(this) ? "есть \u2713" : "нет (это бокс)")
          .append("   источник скорости: ")
          .append(HudOut.hasMeter(this) ? mPrefs.getString(BridgeService.K_SPEED_SOURCE, "GPS") : "н/д (это поле только на ГУ)")
          .append('\n');
        sb.append(CanBridge.status).append('\n');
        sb.append("кадров CAN: всего ").append(CanBridge.rxFrames)
          .append("  VehicleSpeed ").append(CanBridge.rxSpeedFrames).append('\n');
        sb.append("скорость по CAN: ").append(fmtSpd(CanBridge.speedKmh >= 0 ? CanBridge.speedKmh / 3.6f : -1f))
          .append(CanBridge.speedMs == 0 ? "" : ("  (" + (SystemClock.elapsedRealtime() - CanBridge.speedMs) + " мс назад)"))
          .append('\n');
        sb.append("записей отправлено: ").append(CanBridge.txCount)
          .append("   ").append(CanBridge.lastTxStatus).append('\n');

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

        sb.append("\n—— ДИАГ-КАНАЛ ——\n");
        sb.append("diag принято: ").append(BridgeService.DIAG_RX_CNT);
        if (BridgeService.DIAG_RX_MS != 0) sb.append("  (").append((SystemClock.elapsedRealtime() - BridgeService.DIAG_RX_MS) / 1000).append(" c назад)");
        sb.append('\n');
        if (!BridgeService.DIAG_FILE.isEmpty()) sb.append("файл: ").append(BridgeService.DIAG_FILE).append('\n');

        mStatus.setText(sb.toString());
    }

    private String appVersion() {
        try {
            android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            long code = android.os.Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            return pi.versionName + " сборка " + code;
        } catch (Exception e) { return "?"; }
    }

    private HudOut mTestHud; private int mTestIdx = 0;

    private static String fmtSpd(float v) {
        return v < 0 ? "—" : String.format(Locale.US, "%.0f км/ч", v * 3.6f);
    }

    private static int parseIntOr(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
}
