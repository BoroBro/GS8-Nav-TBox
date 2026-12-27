package com.gs8.navtbox;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * NavTBox 3.x: интерфейс «Приборная панель». Слева рейка из трёх разделов (Состояние / Настройки / Для отладки),
 * справа содержимое. Вся работа остаётся в BridgeService, здесь только показ и настройки.
 */
public class MainActivity extends Activity {
    private static final int REQ_PERM = 10;
    private static final int PAGE_STATUS = 0, PAGE_SETTINGS = 1, PAGE_DEBUG = 2;

    private SharedPreferences mPrefs;
    private Ui ui;
    private boolean mGu;
    private int mPage = PAGE_STATUS;
    private final Handler mUi = new Handler(Looper.getMainLooper());
    private final java.util.ArrayList<Object[]> mDeps = new java.util.ArrayList<Object[]>();   // {строка, ключ, группа}: зависимые настройки (серые, пока родитель выключен)
    private final java.util.HashMap<String, View> mRmRow = new java.util.HashMap<String, View>();  // бокс: строки панели «ГУ» по ключу
    private final java.util.ArrayList<View> mGuLock = new java.util.ArrayList<View>();   // группы ГУ, блокируемые режимом «Управление с бокса»
    private TextView mTitle, mCfgState;
    private long mSeenCmd = 0;
    // панель «ГУ» на боксе
    private ScrollView mRemote;
    private boolean mAdv;                                                                          // «Показывать расширенные настройки»
    private final java.util.ArrayList<View> mAdvViews = new java.util.ArrayList<View>();          // строки и группы, видимые только в расширенном режиме
    private final java.util.HashMap<String, LinearLayout> mRmGroupOf = new java.util.HashMap<String, LinearLayout>();  // бокс: ключ -> группа панели «ГУ»
    private final java.util.HashMap<String, View> mRmGap = new java.util.HashMap<String, View>();
    private ScrollView mGuState;      // бокс смотрит на ГУ: вкладка «Состояние» (только чтение)
    private TextView mGuStateTxt;
    private TextView mRmLink, mRmNote;
    private final java.util.HashMap<String, View> mRmCtl = new java.util.HashMap<String, View>();
    private final java.util.HashMap<String, TextView> mRmTag = new java.util.HashMap<String, TextView>();
    private final java.util.HashMap<String, TextView> mRmVal = new java.util.HashMap<String, TextView>();

    private FrameLayout mContent;
    private View[] mPages = new View[3];
    private LinearLayout[] mNav = new LinearLayout[3];
    private TextView mNavDebugLabel;
    private boolean mViewGu;          // какой аппарат показываем в «Состоянии» и «Настройках»; по умолчанию — свой
    private View mLater;              // заглушка для чужого аппарата

    // Состояние
    private LinearLayout mBanner; private TextView mBannerDot, mBannerTitle, mBannerSub;
    private Ui.StatCard[] mCards = new Ui.StatCard[6];
    private Ui.Toggle[] mPills = new Ui.Toggle[4];
    // Настройки
    private EditText mPeerIp;
    private TextView mChecklistSummary;
    private LinearLayout mChecklistBox;
    private TextView mHookTag;
    private Ui.Toggle mDebugToggle, mAdvToggle;
    private View mDbgBox;   // «Отладка» в шапке: виден только в расширенном режиме
    // Отладка
    private LinearLayout mDebugBody;
    private TextView mStatus, mDebugOffNote, mNmeaStatus;

    private final Runnable mTick = new Runnable() { public void run() { render(); mUi.postDelayed(this, 1000); } };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        mPrefs = getSharedPreferences(BridgeService.PREFS, MODE_PRIVATE);
        mGu = HudOut.hasMeter(this);
        mAdv = mPrefs.getBoolean(BridgeService.K_ADV, false);
        mViewGu = mGu;
        int restorePage = PAGE_STATUS, restoreY = 0;
        if (b != null) {   // пересоздание (смена темы, поворот, размера): остаёмся на том же разделе
            restorePage = b.getInt("page", PAGE_STATUS);
            mViewGu = b.getBoolean("viewGu", mGu);
            restoreY = b.getInt("scrollY", 0);
        }
        ui = new Ui(this, isDark());

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.HORIZONTAL);
        outer.setBackgroundColor(ui.bg);

        outer.addView(buildRail(), new LinearLayout.LayoutParams(ui.d(132), ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout main = ui.vbox();
        main.setPadding(ui.d(32), ui.d(18), ui.d(32), ui.d(18));
        outer.addView(main, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        // шапка
        LinearLayout top = ui.hbox();
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = mTitle = ui.text("GS8 Nav TBox · v" + appVersion() + " · " + (mGu ? "это ГУ" : "это бокс"), 20, ui.mut, false);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        // переключатель «ГУ | Бокс» по центру шапки: смотреть состояние и настройки своего или другого аппарата
        View who = ui.segment(new String[]{"ГУ", "Бокс"}, mViewGu ? 0 : 1, new Ui.IntCb() { public void on(int v) {
            mViewGu = (v == 0);
            showPage(mPage);
        }});
        top.addView(who, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView back = ui.button("Закрыть окно", false, new Runnable() { public void run() { moveTaskToBack(true); }});
        back.setBackground(ui.shape(ui.card, 28, ui.line));
        LinearLayout backBox = ui.hbox();
        backBox.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        // расширенные настройки и отладка: переключатели в шапке, чтобы не искать их в «Системе»
        mAdvToggle = ui.toggle(mPrefs.getBoolean(BridgeService.K_ADV, false), new Ui.BoolCb() { public boolean on(boolean v) { return setAdv(v); }});
        mDebugToggle = ui.toggle(mPrefs.getBoolean(BridgeService.K_DEBUG, false), new Ui.BoolCb() { public boolean on(boolean v) { return setDebug(v); }});
        backBox.addView(hdrSwitch("Расширенные", mAdvToggle));
        mDbgBox = hdrSwitch("Отладка", mDebugToggle);
        backBox.addView(mDbgBox);
        backBox.addView(back);
        top.addView(backBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        main.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.d(64)));

        mContent = new FrameLayout(this);
        main.addView(mContent, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        mPages[PAGE_STATUS] = buildStatusPage();
        mPages[PAGE_SETTINGS] = buildSettingsPage();
        mPages[PAGE_DEBUG] = buildDebugPage();
        mLater = buildLaterPage();
        mRemote = buildRemotePanel();
        mContent.addView(mRemote, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        applyAdv();
        mGuState = buildGuStatePage();
        mContent.addView(mGuState, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mContent.addView(mLater, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        for (View v : mPages) mContent.addView(v, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(outer);
        showPage(restorePage);
        if (restoreY > 0 && mPages[PAGE_SETTINGS] instanceof ScrollView) {
            final ScrollView sv = (ScrollView) mPages[PAGE_SETTINGS]; final int y = restoreY;
            sv.post(new Runnable() { public void run() { sv.scrollTo(0, y); }});
        }
        needPerms();
        apply();
    }

    @Override protected void onSaveInstanceState(Bundle o) {
        super.onSaveInstanceState(o);
        o.putInt("page", mPage);
        o.putBoolean("viewGu", mViewGu);
        if (mPages[PAGE_SETTINGS] instanceof ScrollView) o.putInt("scrollY", mPages[PAGE_SETTINGS].getScrollY());
    }

    // ------------------------------------------------------------------ тема

    private boolean isDark() {
        String t = mPrefs.getString(BridgeService.K_THEME, "AUTO");
        if ("DARK".equals(t)) return true;
        if ("LIGHT".equals(t)) return false;
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    // ------------------------------------------------------------------ рейка

    private View buildRail() {
        LinearLayout rail = ui.vbox();
        rail.setBackgroundColor(ui.rail);
        rail.setGravity(Gravity.CENTER_HORIZONTAL);
        rail.setPadding(0, ui.d(20), 0, ui.d(20));
        String[] icons = {"◉", "⚙", "▤"};
        String[] names = {"Состояние", "Настройки", "Для отладки"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            LinearLayout n = ui.vbox();
            n.setGravity(Gravity.CENTER);
            n.addView(ui.text(icons[i], 34, ui.mut, false));
            TextView l = ui.text(names[i], 17, ui.mut, false);
            l.setPadding(0, ui.d(6), 0, 0);
            n.addView(l);
            if (i == PAGE_DEBUG) mNavDebugLabel = l;
            n.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showPage(idx); }});
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ui.d(108), ui.d(96));
            lp.bottomMargin = ui.d(14);
            rail.addView(n, lp);
            mNav[i] = n;
        }
        return rail;
    }

    private void showPage(int p) {
        if (p == PAGE_DEBUG && (!mAdv || !mPrefs.getBoolean(BridgeService.K_DEBUG, false))) {
            // раздел скрыт, пока режим отладки выключен
            toast(mAdv ? "Режим отладки выключен: включите его в Настройках → Система" : "Включите «Показывать расширенные настройки» в Настройках → Система");
            p = PAGE_SETTINGS;
        }
        mPage = p;
        boolean other = (mViewGu != mGu) && p != PAGE_DEBUG;   // чужой аппарат: удалённого доступа пока нет
        boolean remote = other && !mGu;   // бокс смотрит на ГУ: показываем удалённые настройки
        mLater.setVisibility(other && !remote ? View.VISIBLE : View.GONE);
        mRemote.setVisibility(remote && p == PAGE_SETTINGS ? View.VISIBLE : View.GONE);   // «Настройки» ГУ с бокса
        mGuState.setVisibility(remote && p == PAGE_STATUS ? View.VISIBLE : View.GONE);    // «Состояние» ГУ с бокса
        if (remote && !mPrefs.getBoolean(RemoteCfg.K_BOX_USE, false)) { mPrefs.edit().putBoolean(RemoteCfg.K_BOX_USE, true).apply(); apply(); }
        for (int i = 0; i < 3; i++) {
            mPages[i].setVisibility(i == p && !other ? View.VISIBLE : View.GONE);
            boolean on = i == p;
            mNav[i].setBackground(on ? ui.shape(ui.mix(ui.acc, ui.rail, 0.18f), 20, 0) : null);
            int col = on ? ui.acc : ui.mut;
            ((TextView) mNav[i].getChildAt(0)).setTextColor(col);
            ((TextView) mNav[i].getChildAt(1)).setTextColor(col);
        }
        updateNavDebug();
        render();
    }

    /** Бокс смотрит на ГУ, вкладка «Состояние»: только чтение, по данным, которые бокс получает от ГУ. */
    private ScrollView buildGuStatePage() {
        LinearLayout col = ui.vbox();
        col.setPadding(0, ui.d(8), 0, ui.d(8));
        LinearLayout g = ui.group("Состояние ГУ (по данным, которые ГУ присылает на бокс)");
        mGuStateTxt = ui.text("", 22, ui.tx, false);
        g.addView(mGuStateTxt);
        col.addView(g);
        return scroll(col);
    }

    private static String onOff(String v) { return v == null ? "нет данных" : "1".equals(v) ? "включено" : "выключено"; }

    private void renderGuState() {
        if (mGuStateTxt == null || mGuState.getVisibility() != View.VISIBLE) return;
        long now = SystemClock.elapsedRealtime();
        long pktAge = BridgeService.LAST_PKT_MS == 0 ? -1 : now - BridgeService.LAST_PKT_MS;
        boolean linked = RemoteCfg.boxLinked();
        StringBuilder sb = new StringBuilder();
        sb.append("Связь: ").append(linked ? "на связи" : (RemoteCfg.boxHasData() ? "не отвечает, данные из кэша" : "нет данных"));
        if (!RemoteCfg.boxGuVersion().isEmpty()) sb.append("   версия на ГУ: ").append(RemoteCfg.boxGuVersion());
        sb.append("\nПакеты координат от ГУ: ").append(BridgeService.SINK_RECV).append(", последний ").append(fmtAge(pktAge));
        if (BridgeService.GU_ST_RT != 0 && now - BridgeService.GU_ST_RT < 15000) {
            sb.append("\nСпутники ГУ (фикс/видно): ").append(BridgeService.GU_USED).append('/').append(BridgeService.GU_VIEW);
            if (BridgeService.GU_FIX_AGE_S >= 3) sb.append(", нет фикса ").append(BridgeService.GU_FIX_AGE_S).append(" с");
        } else sb.append("\nСпутники ГУ: нет свежих данных");
        sb.append("\n\nНастройки ГУ сейчас (из снимка):");
        sb.append("\n  манёвры на HUD: ").append(onOff(RemoteCfg.boxValue(BridgeService.K_HUD)));
        sb.append("\n  голосовые подсказки: ").append(onOff(RemoteCfg.boxValue(BridgeService.K_TTS)));
        String ss = RemoteCfg.boxValue(BridgeService.K_SPEED_SOURCE);
        sb.append("\n  скорость: ").append(ss == null ? "нет данных" : "AUTO_CAN".equals(ss) ? "с машины (CAN)" : "GPS");
        sb.append("\n  ближний режим: ").append(onOff(RemoteCfg.boxValue(BridgeService.K_NEAR_ON)));
        sb.append("\n\nПодробное состояние ГУ (манёвры, голос, скорость) видно на самом ГУ. Настройки ГУ меняются на вкладке «Настройки».");
        mGuStateTxt.setText(sb.toString());
    }

    /** Заглушка: состояние и настройки второго аппарата пока недоступны (ТЗ удалённого управления готово, не реализовано). */
    private View buildLaterPage() {
        LinearLayout box = ui.vbox();
        box.setGravity(Gravity.CENTER);
        LinearLayout card = ui.vbox();
        card.setBackground(ui.shape(ui.card, 24, ui.line));
        card.setPadding(ui.d(48), ui.d(36), ui.d(48), ui.d(36));
        card.addView(ui.text("Будет доступно позже", 34, ui.tx, true));
        TextView t = ui.text("Настройки бокса с ГУ посмотреть нельзя: управление идёт только в сторону ГУ. Переключите на вкладку своего устройства.", 22, ui.mut, false);
        t.setPadding(0, ui.d(14), 0, 0);
        card.addView(t);
        box.addView(card, new LinearLayout.LayoutParams(ui.d(900), ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    private void updateNavDebug() {
        boolean dbg = mPrefs.getBoolean(BridgeService.K_DEBUG, false);
        mNav[PAGE_DEBUG].setAlpha(dbg ? 1f : 0.4f);
    }

    // ------------------------------------------------------------------ экран «Состояние»

    private View buildStatusPage() {
        LinearLayout page = ui.vbox();

        mBanner = ui.hbox();
        mBanner.setGravity(Gravity.CENTER_VERTICAL);
        mBanner.setPadding(ui.d(26), ui.d(12), ui.d(26), ui.d(12));
        mBannerDot = ui.text("●", 28, ui.ok, false);
        mBanner.addView(mBannerDot);
        LinearLayout bt = ui.vbox();
        bt.setPadding(ui.d(22), 0, 0, 0);
        mBannerTitle = ui.text("", 27, ui.tx, true);
        mBannerSub = ui.text("", 17, ui.mut, false);
        mBannerSub.setPadding(0, ui.d(2), 0, 0);
        bt.addView(mBannerTitle); bt.addView(mBannerSub);
        mBanner.addView(bt);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = ui.d(4); bp.bottomMargin = ui.d(12);
        page.addView(mBanner, bp);

        String[] titles = {"Связь с ГУ", "Откуда координаты", "Скорость", "Манёвры на HUD", "Голосовые подсказки", "Чтение навигатора"};
        if (mGu) titles[0] = "Связь с боксом";
        LinearLayout grid = ui.vbox();
        for (int r = 0; r < 2; r++) {
            LinearLayout row = ui.hbox();
            for (int c = 0; c < 3; c++) {
                Ui.StatCard sc = ui.statCard(titles[r * 3 + c]);
                mCards[r * 3 + c] = sc;
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (c > 0) cp.leftMargin = ui.d(12);
                row.addView(sc.view, cp);
            }
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.d(150));
            if (r > 0) rp.topMargin = ui.d(12);
            grid.addView(row, rp);
        }
        page.addView(grid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // большие переключатели-«таблетки»
        LinearLayout pills = ui.hbox();
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            LinearLayout pill = ui.hbox();
            pill.setGravity(Gravity.CENTER_VERTICAL);
            pill.setBackground(ui.shape(ui.card, 34, ui.line));
            pill.setPadding(ui.d(22), 0, ui.d(10), 0);
            TextView lab = ui.text(pillLabel(i), 19, ui.tx, false);
            pill.addView(lab, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            Ui.Toggle t = ui.toggle(pillState(i), new Ui.BoolCb() { public boolean on(boolean v) { return setPill(idx, v); }});
            mPills[i] = t;
            pill.addView(t);
            LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(0, ui.d(64), 1f);
            if (i > 0) pp.leftMargin = ui.d(12);
            pills.addView(pill, pp);
            if (!pillVisible(i)) pill.setVisibility(View.GONE);
        }
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pl.topMargin = ui.d(12);
        page.addView(pills, pl);
        return page;
    }

    // таблетки: 0 роль (источник/приёмник), 1 HUD (ГУ) / координаты с машины (бокс), 2 озвучка (ГУ) / CV (бокс), 3 виджет
    private String pillLabel(int i) {
        switch (i) {
            case 0: return mGu ? "Передавать координаты на бокс" : "Приёмник координат";
            case 1: return mGu ? "Манёвры на HUD" : "Брать координаты с машины";
            case 2: return mGu ? "Голос" : "Манёвры по экрану (CV)";
            default: return "Виджет на экране";
        }
    }
    private boolean pillVisible(int i) { return true; }
    private boolean pillState(int i) {
        switch (i) {
            case 0: return mPrefs.getBoolean(mGu ? BridgeService.K_SRC : BridgeService.K_SINK, false);
            case 1: return mGu ? mPrefs.getBoolean(BridgeService.K_HUD, false) : !"BOX".equals(mPrefs.getString(BridgeService.K_SRC_MODE, "AUTO"));
            case 2: return mGu ? mPrefs.getBoolean(BridgeService.K_TTS, false) : mPrefs.getBoolean(BridgeService.K_SCREEN, false);
            default: return mPrefs.getBoolean(BridgeService.K_OVERLAY, false);
        }
    }
    private boolean setPill(int i, boolean v) {
        switch (i) {
            case 0: return mGu ? setSource(v) : setSink(v);
            case 1: return mGu ? setHud(v) : setSrcMode(v ? "AUTO" : "BOX");
            case 2: return mGu ? setTts(v) : setCv(v);
            default: return setOverlay(v);
        }
    }

    // ------------------------------------------------------------------ действия-переключатели (с проверками как раньше)

    private boolean setSource(boolean on) {
        if (on && !HudOut.hasMeter(this)) { toast("Это бокс: источник GPS доступен только на ГУ"); return false; }
        mPrefs.edit().putBoolean(BridgeService.K_SRC, on).apply();
        if (on) needPerms();
        apply(); return true;
    }
    private boolean setSink(boolean on) {
        if (on && HudOut.hasMeter(this)) { toast("Это ГУ: приёмник доступен только на боксе"); return false; }
        mPrefs.edit().putBoolean(BridgeService.K_SINK, on).apply();
        if (on) needPerms();
        apply(); return true;
    }
    private boolean cfgLocked() {
        if (mGu && RemoteCfg.locked(mPrefs)) { toast("Управляется с Бокса. Отключите режим в Настройках"); return true; }
        return false;
    }
    private boolean setHud(boolean on) {
        if (cfgLocked()) return false;
        if (on && !HudOut.hasMeter(this)) { toast("Это не ГУ: MeterController не найден — HUD тут недоступен"); return false; }
        mPrefs.edit().putBoolean(BridgeService.K_HUD, on).apply();
        apply(); return true;
    }
    private boolean setTts(boolean on) {
        if (cfgLocked()) return false;
        mPrefs.edit().putBoolean(BridgeService.K_TTS, on).apply();
        BridgeService.TTS_ON = on;
        apply(); return true;
    }
    private boolean setCv(boolean on) {
        mPrefs.edit().putBoolean(BridgeService.K_SCREEN, on).apply();
        BridgeService.SCREEN_ON = on;
        apply(); if (on) toast("Нужен root на боксе"); return true;
    }
    private boolean setSrcMode(String m) {
        mPrefs.edit().putString(BridgeService.K_SRC_MODE, m).apply();
        BridgeService.SRC_MODE = m;
        apply(); return true;
    }
    private boolean setOverlay(boolean on) {
        if (on && !OverlayWidget.canShow(this)) {
            toast("Нужно разрешение «поверх других приложений»");
            askOverlayPerm();
            return false;
        }
        mPrefs.edit().putBoolean(BridgeService.K_OVERLAY, on).apply();
        BridgeService.OVERLAY_ON = on;
        apply(); return true;
    }

    // ------------------------------------------------------------------ экран «Настройки»

    private void lockViews(View v, boolean lock) {
        v.setEnabled(!lock);
        v.setAlpha(lock ? 0.5f : 1f);
        if (v instanceof ViewGroup) { ViewGroup g = (ViewGroup) v; for (int i = 0; i < g.getChildCount(); i++) lockSub(g.getChildAt(i), lock); }
    }
    private void lockSub(View v, boolean lock) {
        v.setEnabled(!lock);
        if (v instanceof ViewGroup) { ViewGroup g = (ViewGroup) v; for (int i = 0; i < g.getChildCount(); i++) lockSub(g.getChildAt(i), lock); }
    }
    /** Пометить последнюю добавленную в группу строку как зависимую (отступ + серая, пока родитель выключен). */
    private void markDep(LinearLayout g, String key) {
        View r = g.getChildAt(g.getChildCount() - 1);
        r.setPadding(r.getPaddingLeft() + ui.d(28), r.getPaddingTop(), r.getPaddingRight(), r.getPaddingBottom());
        mDeps.add(new Object[]{r, key, g});
    }
    /** Серые строки: родитель выключен или (на ГУ) группа заблокирована режимом «Управление с бокса». */
    private void applyDeps() {
        CfgSchema.BoolVals pv = new CfgSchema.BoolVals() { public Boolean on(String k) { return mPrefs.getBoolean(k, CfgSchema.boolDefault(k)); }};
        boolean lk = mGu && RemoteCfg.locked(mPrefs);
        for (Object[] e : mDeps) {
            boolean grey = !CfgSchema.enabled((String) e[1], pv) || (lk && mGuLock.contains(e[2]));
            lockViews((View) e[0], grey);
        }
    }
    private void applyGuLock() {
        if (!mGu) return;
        boolean lk = RemoteCfg.locked(mPrefs);
        for (View v : mGuLock) lockViews(v, lk);
        applyDeps();
    }
    private void renderCfgState() {
        if (mCfgState == null) return;
        boolean on = RemoteCfg.locked(mPrefs);
        String t = !on ? "Режим выключен: настройки меняются здесь"
            : (RemoteCfg.guLinked() ? "Управляется с Бокса · связь есть" : "Управляется с Бокса · бокс пока не отвечает");
        if (on && RemoteCfg.GU_LAST_CMD_MS > 0)
            t += "\nПоследнее изменение с бокса: " + new java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(new java.util.Date(RemoteCfg.GU_LAST_CMD_MS)) + " (" + RemoteCfg.GU_LAST_KEYS + ")";
        mCfgState.setText(t);
        mCfgState.setTextColor(on ? ui.warn : ui.mut);
        mCfgState.setPadding(0, ui.d(6), 0, ui.d(10));
    }

    // ------------------------------------------------------------------ панель «ГУ» на боксе (удалённые настройки)

    private ScrollView buildRemotePanel() {
        LinearLayout col = ui.vbox();
        col.setPadding(0, ui.d(8), 0, ui.d(8));
        LinearLayout hdr = ui.group("Связь с ГУ");
        mRmLink = ui.text("", 22, ui.tx, true);
        mRmNote = ui.text("", 17, ui.mut, false);
        mRmNote.setPadding(0, ui.d(4), 0, ui.d(8));
        hdr.addView(mRmLink); hdr.addView(mRmNote);
        col.addView(hdr); gap(col);
        String grp = null; LinearLayout g = null; View curGap = null; String lastKey = null;
        for (final CfgSchema.Def d : CfgSchema.ALL) {
            if (!d.group.equals(grp)) { if (g != null) { col.addView(g); curGap = gap(col); mRmGap.put(lastKey, curGap); } g = ui.group(d.group); grp = d.group; }
            lastKey = d.key; mRmGroupOf.put(d.key, g);
            final TextView tag = ui.tag("—", Ui.WARN);
            mRmTag.put(d.key, tag);
            LinearLayout ctl = ui.hbox(); ctl.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tp.rightMargin = ui.d(14);
            ctl.addView(tag, tp);
            View c;
            if (d.type == CfgSchema.B) {
                c = ui.toggle(false, new Ui.BoolCb() { public boolean on(final boolean v) {
                    if (d.confirm && v) {
                        new android.app.AlertDialog.Builder(MainActivity.this).setTitle(d.label)
                            .setMessage("Включить на ГУ? Данные пойдут на приборную панель машины.")
                            .setPositiveButton("Включить", new android.content.DialogInterface.OnClickListener() { public void onClick(android.content.DialogInterface x, int w) {
                                RemoteCfg.boxSet(d.key, "1"); renderRemote(); }})
                            .setNegativeButton("Отмена", null).show();
                        return false;
                    }
                    RemoteCfg.boxSet(d.key, v ? "1" : "0"); return true;
                }});
            } else if (d.type == CfgSchema.E || d.allowed != null) {
                final int n = d.type == CfgSchema.E ? d.enums.length : d.allowed.length;
                c = ui.segment(d.enumLabels, 0, new Ui.IntCb() { public void on(int v) {
                    RemoteCfg.boxSet(d.key, d.type == CfgSchema.E ? d.enums[v] : String.valueOf(d.allowed[v])); }});
            } else {
                final Ui.Stepper st = ui.stepper("—", null, null);
                mRmVal.put(d.key, st.value);
                c = stepperView(st.view, new Runnable() { public void run() { remoteStep(d, -1); }}, new Runnable() { public void run() { remoteStep(d, 1); }});
            }
            mRmCtl.put(d.key, c);
            ctl.addView(c);
            ui.row(g, d.label, d.sub, ctl);
            View rowV = g.getChildAt(g.getChildCount() - 1);
            if (CfgSchema.parentOf(d.key) != null)
                rowV.setPadding(rowV.getPaddingLeft() + ui.d(28), rowV.getPaddingTop(), rowV.getPaddingRight(), rowV.getPaddingBottom());
            mRmRow.put(d.key, rowV);
            if (CfgSchema.isAdv(d.key)) markAdv(rowV);
        }
        if (g != null) { col.addView(g); mRmGap.put(lastKey, gap(col)); }
        return scroll(col);
    }

    private void remoteStep(CfgSchema.Def d, int dir) {
        String cur = RemoteCfg.boxValue(d.key);
        if (cur == null) { toast("Нет данных от ГУ"); return; }
        int v = parseIntOr(cur, d.min) + dir * d.step;
        v = Math.max(d.min, Math.min(d.max, v));
        RemoteCfg.boxSet(d.key, String.valueOf(v));
        renderRemote();
    }

    /** Значение целой настройки на панели бокса с правильной единицей: %, км/ч, с или м; знак «+» только у поправок. */
    private static String fmtRemoteInt(String key, int n) {
        if (key.equals(BridgeService.K_NEAR_COEF)) return signed(n) + " %";
        if (key.equals(BridgeService.K_TTS_VOL)) return n + " %";
        if (key.equals(BridgeService.K_TTS_MARGIN) || key.equals(BridgeService.K_TTS_M_FASTKMH)) return n + " км/ч";
        if (key.equals(BridgeService.K_TTS_CAM_REACH)) return n + " с";
        if (key.equals(BridgeService.K_DIST_OFS)) return signed(n) + " м";
        return n + " м";
    }

    private void renderRemote() {
        if (mRmLink == null || mRemote.getVisibility() != View.VISIBLE) return;
        boolean linked = RemoteCfg.boxLinked(), has = RemoteCfg.boxHasData();
        mRmLink.setText(linked ? "● ГУ на связи" : (has ? "○ ГУ не отвечает: показаны данные из кэша" : "○ Нет данных от ГУ"));
        mRmLink.setTextColor(linked ? ui.ok : ui.warn);
        StringBuilder note = new StringBuilder();
        if (linked && !RemoteCfg.boxGuVersion().isEmpty()) note.append("Версия на ГУ: ").append(RemoteCfg.boxGuVersion()).append('\n');
        if (!linked && RemoteCfg.boxCacheAgeMs() >= 0) note.append("Данные от ").append(new java.text.SimpleDateFormat("HH:mm", Locale.US).format(new java.util.Date(System.currentTimeMillis() - RemoteCfg.boxCacheAgeMs()))).append('\n');
        if (!linked) note.append("Правки не теряются: уйдут на ГУ, когда связь вернётся.\n");
        note.append("На ГУ должен быть включён режим «Управление с бокса» (Настройки → Управление с бокса).");
        if (RemoteCfg.boxSchemaMismatch()) note.append("\nВерсии приложений на ГУ и боксе различаются: обновите ГУ.");
        if (!RemoteCfg.BOX_NOTICE.isEmpty()) note.append('\n').append(RemoteCfg.BOX_NOTICE);
        mRmNote.setText(note.toString());
        for (CfgSchema.Def d : CfgSchema.ALL) {
            String val = RemoteCfg.boxValue(d.key);
            TextView tag = mRmTag.get(d.key); View c = mRmCtl.get(d.key);
            String rej = RemoteCfg.boxRejected(d.key);
            int lvl; String txt;
            if (val == null) { txt = "нет данных"; lvl = Ui.WARN; }
            else if (rej != null) { txt = "отклонено"; lvl = Ui.ERR; }
            else if (RemoteCfg.boxPending(d.key)) { txt = linked ? "отправляется" : "ожидает связи"; lvl = Ui.WARN; }
            else { txt = linked ? "применено" : "из кэша"; lvl = linked ? Ui.OK : Ui.WARN; }
            tag.setText(txt); tag.setTextColor(ui.levelColor(lvl));
            tag.setBackground(ui.shape(ui.mix(ui.levelColor(lvl), ui.card, 0.16f), 14, 0));
            c.setAlpha(val == null ? 0.4f : (linked ? 1f : 0.7f));
            if (val == null) continue;
            if (c instanceof Ui.Toggle) ((Ui.Toggle) c).set("1".equals(val));
            else if (c instanceof Ui.Segment) {
                int idx = 0;
                if (d.type == CfgSchema.E) { for (int i = 0; i < d.enums.length; i++) if (d.enums[i].equals(val)) idx = i; }
                else { for (int i = 0; i < d.allowed.length; i++) if (String.valueOf(d.allowed[i]).equals(val)) idx = i; }
                ((Ui.Segment) c).set(idx);
            } else if (mRmVal.get(d.key) != null) {
                int n = parseIntOr(val, 0);
                mRmVal.get(d.key).setText(fmtRemoteInt(d.key, n));
            }
        }
        // зависимые настройки серые, пока родитель выключен на ГУ (нет данных о родителе: не серим)
        CfgSchema.BoolVals rv = new CfgSchema.BoolVals() { public Boolean on(String k) {
            String v = RemoteCfg.boxValue(k); return v == null ? null : Boolean.valueOf("1".equals(v)); }};
        for (CfgSchema.Def d : CfgSchema.ALL) {
            View r = mRmRow.get(d.key);
            if (r != null && CfgSchema.parentOf(d.key) != null) lockViews(r, !CfgSchema.enabled(d.key, rv));
        }
    }

    private ScrollView scroll(View inner) {
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(inner, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return sv;
    }

    private View gap(LinearLayout col) {
        View v = new View(this);
        col.addView(v, new LinearLayout.LayoutParams(1, ui.d(10)));
        return v;
    }
    /** Последняя добавленная в группу строка видна только в расширенном режиме. */
    /** Строка-степпер целой настройки зоны камеры (расширенная, зависит от «Только в зоне камер»); значение применяется сразу через loadPrefs(). */
    private void camStepper(LinearLayout g, String title, String sub, final String key, final int def, final int min, final int max, final int step, final String unit) {
        final Ui.Stepper st = ui.stepper(mPrefs.getInt(key, def) + " " + unit, null, null);
        ui.row(g, title, sub, stepperView(st.view, new Runnable() { public void run() {
            int c = Math.max(min, mPrefs.getInt(key, def) - step);
            mPrefs.edit().putInt(key, c).apply(); apply(); st.value.setText(c + " " + unit);
        }}, new Runnable() { public void run() {
            int c = Math.min(max, mPrefs.getInt(key, def) + step);
            mPrefs.edit().putInt(key, c).apply(); apply(); st.value.setText(c + " " + unit);
        }}));
        markDep(g, BridgeService.K_TTS_CAM);
        advRow(g);
    }

    /** Переключатель манёвра в озвучке: значение сохраняется и применяется через loadPrefs() (apply()). */
    private void ttsToggle(LinearLayout g, String title, String sub, final String key, boolean def, String depKey) {
        ui.row(g, title, sub, ui.toggle(mPrefs.getBoolean(key, def), new Ui.BoolCb() { public boolean on(boolean v) {
            if (cfgLocked()) return false;
            mPrefs.edit().putBoolean(key, v).apply(); apply(); applyDeps(); return true; }}));
        markDep(g, key);
    }

    private void advRow(LinearLayout g) { View r = g.getChildAt(g.getChildCount() - 1); mAdvViews.add(r); markAdv(r); }
    /** Метка «Расширенная» под названием строки (строка = hbox, слева vbox: название, подпись, условия). */
    private void markAdv(View row) {
        if (!(row instanceof LinearLayout)) return;
        View l = ((LinearLayout) row).getChildAt(0);
        if (!(l instanceof LinearLayout)) return;
        LinearLayout left = (LinearLayout) l;
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = ui.d(3);
        left.addView(ui.advChip(), Math.min(1, left.getChildCount()), p);
    }
    /** Вся группа (с отступом после неё) видна только в расширенном режиме. */
    private void advGroup(LinearLayout g, View gapView) {
        mAdvViews.add(g); if (gapView != null) mAdvViews.add(gapView);
        View h = g.getChildAt(0);
        if (h instanceof TextView) ((TextView) h).setText(((TextView) h).getText() + "  ·  РАСШИРЕННАЯ");
    }
    /** Подпись + переключатель для шапки. */
    private LinearLayout hdrSwitch(String label, View toggle) {
        LinearLayout b = ui.hbox();
        b.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = ui.text(label, 17, ui.mut, false);
        t.setPadding(0, 0, ui.d(8), 0);
        b.addView(t);
        b.addView(toggle);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        b.setLayoutParams(p);
        b.setPadding(0, 0, ui.d(18), 0);
        return b;
    }
    private void applyAdv() {
        if (mDbgBox != null) mDbgBox.setVisibility(mAdv ? View.VISIBLE : View.GONE);
        for (View v : mAdvViews) v.setVisibility(mAdv ? View.VISIBLE : View.GONE);
        if (mNav[PAGE_DEBUG] != null) mNav[PAGE_DEBUG].setVisibility(mAdv ? View.VISIBLE : View.GONE);
        // панель «ГУ» на боксе: расширенные строки схемы и пустые группы
        java.util.HashMap<LinearLayout, Boolean> any = new java.util.HashMap<LinearLayout, Boolean>();
        for (CfgSchema.Def d : CfgSchema.ALL) {
            View r = mRmRow.get(d.key); LinearLayout gr = mRmGroupOf.get(d.key);
            if (r == null || gr == null) continue;
            boolean vis = mAdv || !CfgSchema.isAdv(d.key);
            r.setVisibility(vis ? View.VISIBLE : View.GONE);
            if (vis) any.put(gr, true); else if (!any.containsKey(gr)) any.put(gr, false);
        }
        for (java.util.Map.Entry<LinearLayout, Boolean> e : any.entrySet()) {
            int vis = e.getValue() ? View.VISIBLE : View.GONE;
            e.getKey().setVisibility(vis);
            for (java.util.Map.Entry<String, LinearLayout> k : mRmGroupOf.entrySet())
                if (k.getValue() == e.getKey() && mRmGap.get(k.getKey()) != null) mRmGap.get(k.getKey()).setVisibility(vis);
        }
    }
    private boolean setAdv(boolean on) {
        mPrefs.edit().putBoolean(BridgeService.K_ADV, on).apply();
        mAdv = on;
        if (!on && mPrefs.getBoolean(BridgeService.K_DEBUG, false)) { setDebug(false); if (mDebugToggle != null) mDebugToggle.set(false); }   // без расширенных отладку не выключить, поэтому гасим её сами
        if (!on && mPage == PAGE_DEBUG) showPage(PAGE_SETTINGS);
        applyAdv();
        return true;
    }

    // Пометки условий у настроек: что нужно кроме самого переключателя
    private View[] needRoot() { return new View[]{ ui.need("Нужен root", true) }; }
    private View[] needMockApp() { return new View[]{ ui.need("Выбрать приложение подмены в «Для разработчиков»", false) }; }
    private View[] needFw() { return new View[]{ ui.need("Зависит от прошивки ГУ", false) }; }

    private View buildSettingsPage() {
        mGuLock.clear(); mDeps.clear(); mAdvViews.clear();
        LinearLayout cols = ui.hbox();
        cols.setPadding(0, ui.d(8), 0, ui.d(8));
        LinearLayout left = ui.vbox(), right = ui.vbox();
        LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        l2.leftMargin = ui.d(14);
        cols.addView(left, l1); cols.addView(right, l2);

        // ---------- Роль и связь
        LinearLayout g = ui.group("Роль и связь");
        if (mGu) {
            ui.row(g, "Передавать координаты на бокс", "ГУ — источник GPS и скорости",
                ui.toggle(mPrefs.getBoolean(BridgeService.K_SRC, false), new Ui.BoolCb() { public boolean on(boolean v) { return setSource(v); }}));
        } else {
            ui.row(g, "Принимать координаты (приёмник)", "Бокс получает GPS машины и отдаёт его навигатору",
                ui.toggle(mPrefs.getBoolean(BridgeService.K_SINK, false), new Ui.BoolCb() { public boolean on(boolean v) { return setSink(v); }}));
        }
        LinearLayout ipBox = ui.hbox();
        ipBox.setGravity(Gravity.CENTER_VERTICAL);
        mPeerIp = new EditText(this);
        mPeerIp.setHint("найдётся сам");
        mPeerIp.setSingleLine(true);
        mPeerIp.setTextColor(ui.tx); mPeerIp.setHintTextColor(ui.mut);
        mPeerIp.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.d(21));
        mPeerIp.setText(mPrefs.getString(BridgeService.K_PEER, ""));
        mPeerIp.setBackground(ui.shape(ui.bg, 16, 0));
        mPeerIp.setPadding(ui.d(16), 0, ui.d(16), 0);
        ipBox.addView(mPeerIp, new LinearLayout.LayoutParams(ui.d(230), ui.d(56)));
        TextView ipSave = ui.button("Сохранить", true, new Runnable() { public void run() {
            String ip = mPeerIp.getText().toString().trim();
            mPrefs.edit().putString(BridgeService.K_PEER, ip).apply();
            BridgeService.PEER = ip;
            apply(); toast("IP сохранён");
        }});
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui.d(56));
        sp.leftMargin = ui.d(10);
        ipBox.addView(ipSave, sp);
        ui.row(g, mGu ? "IP бокса" : "IP головного устройства", "Обычно находится сам; вручную — если связи нет", ipBox);
        left.addView(g); gap(left);

        if (!mGu) {
            // ---------- Координаты (бокс)
            g = ui.group("Координаты");
            final String[] sm = {"AUTO", "CAR", "BOX"};
            int si = indexOf(sm, mPrefs.getString(BridgeService.K_SRC_MODE, "AUTO"));
            ui.row(g, "Источник координат и скорости", "Авто сам выбирает между машиной и боксом", needMockApp(),
                ui.segment(new String[]{"Авто", "Только ГУ", "Только бокс"}, si, new Ui.IntCb() { public void on(int v) { setSrcMode(sm[v]); }}));
            ui.row(g, "Откуда навигатор берёт координаты", "Авто: mock-провайдер по арбитру (нужно выбрать приложение подмены в «Для разработчиков», root не нужен). Только mock: то же без моста. x7_gps: координаты ГУ идут в нативный gps-провайдер бокса, mock не нужен; приложение пишет в x7_gps само (root не нужен), а если стоит демон gpsbridge, использует его. Свой GNSS бокса: мост молчит, mock не нужен, скорость CAN не подаётся; собственного приёмника у бокса нет, так что это только то, что даёт штатный источник GPS бокса",
                new View[]{ ui.need("x7_gps: в настройках бокса «Источник GPS» = Original vehicle GPS", false), ui.need("Свой GNSS бокса: только при выключенном Original vehicle GPS" + oemGpsNote(), false) },
                ui.segment(new String[]{"Авто", "Только mock", "x7_gps", "Свой GNSS бокса"}, mPrefs.getInt(BridgeService.K_LOC_OUT, 0), new Ui.IntCb() { public void on(int v) {
                    mPrefs.edit().putInt(BridgeService.K_LOC_OUT, v).apply(); BridgeService.LOC_OUT = v; apply(); }}));
            final String[] am = {"HU", "BEST"};
            ui.row(g, "Если у машины и бокса разные данные", "Кому доверять в режиме «Авто»",
                ui.segment(new String[]{"Машине", "Лучшему по спутникам"}, indexOf(am, mPrefs.getString(BridgeService.K_ARB_MODE, "HU")), new Ui.IntCb() { public void on(int v) {
                    mPrefs.edit().putString(BridgeService.K_ARB_MODE, am[v]).apply();
                    BridgeService.ARB_MODE = am[v]; apply();
                }}));
            advRow(g);
            ui.row(g, "Плавное движение по карте", "Достраивает позицию между обновлениями",
                ui.segment(new String[]{"Выкл", "Слабо", "Средне", "Сильно"}, mPrefs.getInt(BridgeService.K_SMOOTH_LVL, 2), new Ui.IntCb() { public void on(int v) {
                    mPrefs.edit().putInt(BridgeService.K_SMOOTH_LVL, v).apply();
                    BridgeService.SMOOTH_LVL = v; BridgeService.SMOOTH = v > 0; apply();
                }}));
            ui.row(g, "Держать подмену координат всегда", "Yango не уходит на сотовые вышки при сбое связи с ГУ", needMockApp(),
                ui.toggle(mPrefs.getBoolean(BridgeService.K_MOCK_STICKY, false), new Ui.BoolCb() { public boolean on(boolean v) {
                    mPrefs.edit().putBoolean(BridgeService.K_MOCK_STICKY, v).apply();
                    BridgeService.MOCK_STICKY = v; return true;
                }}));
            advRow(g);
            ui.row(g, "Скорость машины, если GPS ГУ пропал", "Если координаты ГУ негодны, а скорость CAN идёт, навигатор получает координаты бокса со скоростью машины, а не слабый GNSS бокса. Выключите, чтобы брать скорость бокса", ui.toggle(mPrefs.getBoolean(BridgeService.K_CAN_ON_BOX, true), new Ui.BoolCb() { public boolean on(boolean v) {
                    mPrefs.edit().putBoolean(BridgeService.K_CAN_ON_BOX, v).apply(); BridgeService.CAN_ON_BOX = v; apply(); return true; }}));
            final Ui.Stepper sc = ui.stepper(signed(mPrefs.getInt(BridgeService.K_SPD_CORR, 0)) + " км/ч", null, null);
            ui.row(g, "Поправка скорости", "Если показания расходятся с приборкой (−5…+10 км/ч)", stepperView(sc.view, new Runnable() { public void run() {
                int c = Math.max(-5, mPrefs.getInt(BridgeService.K_SPD_CORR, 0) - 1);
                mPrefs.edit().putInt(BridgeService.K_SPD_CORR, c).apply(); BridgeService.SPD_CORR_KMH = c;
                sc.value.setText(signed(c) + " км/ч");
            }}, new Runnable() { public void run() {
                int c = Math.min(10, mPrefs.getInt(BridgeService.K_SPD_CORR, 0) + 1);
                mPrefs.edit().putInt(BridgeService.K_SPD_CORR, c).apply(); BridgeService.SPD_CORR_KMH = c;
                sc.value.setText(signed(c) + " км/ч");
            }}));
            left.addView(g); gap(left);

            // ---------- Чтение навигатора (бокс)
            g = ui.group("Чтение навигатора");
            final String[] np = {"AUTO", "YANDEX", "GENERIC"};
            ui.row(g, "Какой навигатор", "Откуда брать повороты",
                ui.segment(new String[]{"Авто", "Yango", "Другой"}, indexOf(np, mPrefs.getString(BridgeService.K_NAV_PROFILE, "AUTO")), new Ui.IntCb() { public void on(int v) {
                    mPrefs.edit().putString(BridgeService.K_NAV_PROFILE, np[v]).apply();
                }}));
            advRow(g);
            ui.row(g, "Доступ к уведомлениям", "Нужен, чтобы читать повороты Yango",
                ui.button("Открыть", false, new Runnable() { public void run() {
                    try { startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")); }
                    catch (Exception e) { toast("Откройте: Настройки → Доступ к уведомлениям"); }
                }}));
            ui.row(g, "Чтение с экрана (спец. возможности)", "Запасной способ чтения поворотов",
                ui.button("Открыть", false, new Runnable() { public void run() {
                    try { startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
                    catch (Exception e) { toast("Откройте: Настройки → Специальные возможности"); }
                }}));
            advRow(g);
            ui.row(g, "Манёвры по скриншоту (CV)", "Читает стрелки и цифры Yango с экрана", needRoot(),
                ui.toggle(mPrefs.getBoolean(BridgeService.K_SCREEN, false), new Ui.BoolCb() { public boolean on(boolean v) { return setCv(v); }}));
            mHookTag = ui.tag("", Ui.OFF);
            ui.row(g, "Статус хука скрытия подмены в Yango", "Только индикатор. Хук включается и выключается в приложении Vector (модуль «GS8 Nav TBox», область: только Yango)",
                new View[]{ ui.need("Нужен root", true), ui.need("Magisk + Vector/LSPosed", false) }, mHookTag);
            advRow(g);
            mHookTag.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { showHookHelp(); }});
            ui.row(g, "Скорость в «Стрелке»", "Если скорость в Стрелке уже идёт, ничего делать не нужно. Иначе включите «Внешний GPS» в Стрелке (Другие устройства)", new View[]{ ui.need("Root нужен один раз: добавить скрытый ключ", true) },
                ui.button("Инструкция", false, new Runnable() { public void run() { showStrelkaHelp(); }}));
            left.addView(g); gap(left);
        } else {
            // ---------- Управление с бокса (ГУ)
            g = ui.group("Управление с бокса");
            mCfgState = ui.text("", 16, ui.mut, false);
            ui.row(g, "Управлять этим ГУ с бокса", "Настройки ГУ меняются в приложении на боксе, здесь они блокируются, чтобы не расходились", new View[]{ ui.need("Нужна связь с боксом", false) },
                ui.toggle(mPrefs.getBoolean(RemoteCfg.K_REMOTE_ON, false), new Ui.BoolCb() { public boolean on(boolean v) {
                    mPrefs.edit().putBoolean(RemoteCfg.K_REMOTE_ON, v).apply();
                    apply(); applyGuLock(); renderCfgState(); return true;
                }}));
            g.addView(mCfgState);
            left.addView(g); gap(left);

            // ---------- Манёвры на HUD (ГУ)
            g = ui.group("Манёвры на HUD");
            ui.row(g, "Показывать манёвры на HUD", "Вывод на приборную панель", needFw(),
                ui.toggle(mPrefs.getBoolean(BridgeService.K_HUD, false), new Ui.BoolCb() { public boolean on(boolean v) { return setHud(v); }}));
            ui.row(g, "Голосовые подсказки поворотов", null,
                ui.toggle(mPrefs.getBoolean(BridgeService.K_TTS, false), new Ui.BoolCb() { public boolean on(boolean v) { boolean r = setTts(v); applyDeps(); return r; }}));
            final int[] leadv = {100, 150, 200, 300, 500, 700, 1000};
            int li = 3; int curL = mPrefs.getInt(BridgeService.K_TTS_LEAD, 300);
            for (int i = 0; i < leadv.length; i++) if (leadv[i] == curL) li = i;
            ui.row(g, "За сколько до манёвра говорить", "Одна фраза «Через N метров…» на манёвр, без повторов",
                ui.segment(new String[]{"100 м", "150 м", "200 м", "300 м", "500 м", "700 м", "1 км"}, li, new Ui.IntCb() { public void on(int v) {
                    if (cfgLocked()) return;
                    mPrefs.edit().putInt(BridgeService.K_TTS_LEAD, leadv[v]).apply();
                    TtsAnnouncer.leadM = leadv[v];
                }}));
            markDep(g, BridgeService.K_TTS_LEAD);
            ui.row(g, "Говорить только о выбранных манёврах", "Выключено — озвучиваются все манёвры",
                ui.toggle(mPrefs.getBoolean(BridgeService.K_TTS_SEL, true), new Ui.BoolCb() { public boolean on(boolean v) {
                    if (cfgLocked()) return false;
                    mPrefs.edit().putBoolean(BridgeService.K_TTS_SEL, v).apply(); apply(); applyDeps(); return true; }}));
            markDep(g, BridgeService.K_TTS_SEL);
            ttsToggle(g, "Развороты", null, BridgeService.K_TTS_M_UTURN, true, BridgeService.K_TTS_SEL);
            ttsToggle(g, "Кольца", null, BridgeService.K_TTS_M_ROUND, true, BridgeService.K_TTS_SEL);
            ttsToggle(g, "Резкие повороты", null, BridgeService.K_TTS_M_SHARP, true, BridgeService.K_TTS_SEL);
            ttsToggle(g, "Повороты налево и направо", null, BridgeService.K_TTS_M_TURN, false, BridgeService.K_TTS_SEL);
            ttsToggle(g, "Плавные повороты и перестроения", null, BridgeService.K_TTS_M_SOFT, false, BridgeService.K_TTS_SEL);
            ttsToggle(g, "«Прямо», съезды и развилки", "Yango часто так обозначает съезды", BridgeService.K_TTS_M_AHEAD, false, BridgeService.K_TTS_SEL);
            ttsToggle(g, "«Вы прибыли»", null, BridgeService.K_TTS_M_FINISH, true, BridgeService.K_TTS_SEL);
            ttsToggle(g, "Любые повороты на скорости выше порога", "Чтобы успеть среагировать на ходу", BridgeService.K_TTS_M_FAST, true, BridgeService.K_TTS_SEL);
            final Ui.Stepper fs = ui.stepper(mPrefs.getInt(BridgeService.K_TTS_M_FASTKMH, 60) + " км/ч", null, null);
            ui.row(g, "Порог скорости", "км/ч", stepperView(fs.view, new Runnable() { public void run() {
                if (cfgLocked()) return;
                int c = Math.max(30, mPrefs.getInt(BridgeService.K_TTS_M_FASTKMH, 60) - 10);
                mPrefs.edit().putInt(BridgeService.K_TTS_M_FASTKMH, c).apply(); apply(); fs.value.setText(c + " км/ч");
            }}, new Runnable() { public void run() {
                if (cfgLocked()) return;
                int c = Math.min(130, mPrefs.getInt(BridgeService.K_TTS_M_FASTKMH, 60) + 10);
                mPrefs.edit().putInt(BridgeService.K_TTS_M_FASTKMH, c).apply(); apply(); fs.value.setText(c + " км/ч");
            }}));
            markDep(g, BridgeService.K_TTS_M_FASTKMH);
            final String[] chv = {"MEDIA", "GIS", "GIS11"};
            int ci = 1; String curC = mPrefs.getString(BridgeService.K_TTS_CH, "GIS");
            for (int i = 0; i < chv.length; i++) if (chv[i].equals(curC)) ci = i;
            ui.row(g, "Канал озвучки", "Навигация ГУ (GIS): отдельная громкость навигации; Медиа: громкость музыки", 
                ui.segment(new String[]{"Медиа", "Навигация ГУ", "Нав. (поток 11)"}, ci, new Ui.IntCb() { public void on(int v) {
                    if (cfgLocked()) return;
                    mPrefs.edit().putString(BridgeService.K_TTS_CH, chv[v]).apply();
                    TtsAnnouncer.channel = chv[v];
                }}));
            final Ui.Stepper vs = ui.stepper(mPrefs.getInt(BridgeService.K_TTS_VOL, 100) + " %", null, null);
            ui.row(g, "Громкость озвучки", "%; мягкая регулировка поверх громкости канала, если даже минимум на ГУ слишком громко", stepperView(vs.view, new Runnable() { public void run() {
                if (cfgLocked()) return;
                int c = Math.max(10, mPrefs.getInt(BridgeService.K_TTS_VOL, 100) - 10);
                mPrefs.edit().putInt(BridgeService.K_TTS_VOL, c).apply(); TtsAnnouncer.volume = c; vs.value.setText(c + " %");
            }}, new Runnable() { public void run() {
                if (cfgLocked()) return;
                int c = Math.min(100, mPrefs.getInt(BridgeService.K_TTS_VOL, 100) + 10);
                mPrefs.edit().putInt(BridgeService.K_TTS_VOL, c).apply(); TtsAnnouncer.volume = c; vs.value.setText(c + " %");
            }}));
            ui.row(g, "Озвучить пример", "Проверка голоса и канала: скажет фразу сразу, тумблер не нужен", null,
                ui.button("Озвучить", false, new Runnable() { public void run() { toast(TtsAnnouncer.speakTest()); }}));
            final int[] hold = {0, 3, 5, 7, 10, 15};
            int hi = 3; int curH = mPrefs.getInt(BridgeService.K_FINISH_HOLD_S, 7);
            for (int i = 0; i < hold.length; i++) if (hold[i] == curH) hi = i;
            ui.row(g, "Сколько держать «Вы прибыли»", null,
                ui.segment(new String[]{"Нет", "3 с", "5 с", "7 с", "10 с", "15 с"}, hi, new Ui.IntCb() { public void on(int v) {
                    mPrefs.edit().putInt(BridgeService.K_FINISH_HOLD_S, hold[v]).apply();
                    BridgeService.FINISH_HOLD_S = hold[v]; apply();
                }}));
            ui.row(g, "Откуда брать скорость", "GPS или шина CAN машины", needFw(),
                ui.segment(new String[]{"GPS", "С машины (CAN)"}, "AUTO_CAN".equals(mPrefs.getString(BridgeService.K_SPEED_SOURCE, "GPS")) ? 1 : 0, new Ui.IntCb() { public void on(int v) {
                    if (v == 1 && !CanBridge.hasCanService(MainActivity.this)) { toast("Это не ГУ: CAN-скорость тут недоступна"); return; }
                    mPrefs.edit().putString(BridgeService.K_SPEED_SOURCE, v == 1 ? "AUTO_CAN" : "GPS").apply(); apply();
                }}));
            ui.row(g, "Скорость в навигаторе как на приборке", "Yango и «Стрелка» показывают скорость как стрелка приборки, а не заниженную реальную. Путь до манёвра считается по реальной скорости", ui.toggle(mPrefs.getBoolean(BridgeService.K_X_ICMSPD, false), new Ui.BoolCb() { public boolean on(boolean v) {
                    mPrefs.edit().putBoolean(BridgeService.K_X_ICMSPD, v).apply(); BridgeService.X_ICMSPD = v; apply(); return true; }}));
            mGuLock.add(g);
            left.addView(g); gap(left);

            // ---------- Озвучка лимита скорости (ГУ)
            g = ui.group("Озвучка лимита скорости");
            ui.row(g, "Озвучивать лимит скорости", "Говорит «Лимит 60 км/ч» при смене знака на карте Yango",
                ui.toggle(mPrefs.getBoolean(BridgeService.K_TTS_LIM, false), new Ui.BoolCb() { public boolean on(boolean v) {
                    mPrefs.edit().putBoolean(BridgeService.K_TTS_LIM, v).apply(); BridgeService.TTS_LIM = v; apply(); applyDeps(); return true; }}));
            ui.row(g, "Озвучивать превышение скорости", "«Внимание. Снизьте скорость. Лимит 60 км/ч»",
                ui.toggle(mPrefs.getBoolean(BridgeService.K_TTS_OVER, false), new Ui.BoolCb() { public boolean on(boolean v) {
                    mPrefs.edit().putBoolean(BridgeService.K_TTS_OVER, v).apply(); BridgeService.TTS_OVER = v; apply(); applyDeps(); return true; }}));
            final String[] alv = {"WORD", "CHIME", "CHIME_ONLY", "SHORT"};
            int ali = 0; String curA = mPrefs.getString(BridgeService.K_TTS_ALERT, "WORD");
            for (int i = 0; i < alv.length; i++) if (alv[i].equals(curA)) ali = i;
            ui.row(g, "Как предупреждать о превышении", "Сигнал есть только у голоса Leah; у других движков говорится фраза",
                ui.segment(new String[]{"Слова", "Сигнал + N", "Сигнал", "Только N"}, ali, new Ui.IntCb() { public void on(int v) {
                    if (cfgLocked()) return;
                    mPrefs.edit().putString(BridgeService.K_TTS_ALERT, alv[v]).apply(); TtsAnnouncer.alertStyle = alv[v];
                }}));
            markDep(g, BridgeService.K_TTS_ALERT);
            final Ui.Stepper ms = ui.stepper(mPrefs.getInt(BridgeService.K_TTS_MARGIN, 0) + " км/ч", null, null);
            ui.row(g, "Допуск превышения", "км/ч; говорить, когда скорость больше лимита плюс допуск", stepperView(ms.view, new Runnable() { public void run() {
                int c = Math.max(0, mPrefs.getInt(BridgeService.K_TTS_MARGIN, 0) - 1);
                mPrefs.edit().putInt(BridgeService.K_TTS_MARGIN, c).apply(); BridgeService.TTS_MARGIN = c;
                ms.value.setText(c + " км/ч");
            }}, new Runnable() { public void run() {
                int c = Math.min(30, mPrefs.getInt(BridgeService.K_TTS_MARGIN, 0) + 1);
                mPrefs.edit().putInt(BridgeService.K_TTS_MARGIN, c).apply(); BridgeService.TTS_MARGIN = c;
                ms.value.setText(c + " км/ч");
            }}));
            markDep(g, BridgeService.K_TTS_MARGIN);
            final int[] gapv = {5, 10, 20, 30, 60};
            int gi = 2; int curG = mPrefs.getInt(BridgeService.K_TTS_OVER_GAP, 20);
            for (int i = 0; i < gapv.length; i++) if (gapv[i] == curG) gi = i;
            ui.row(g, "Повторять не чаще, чем раз в", null,
                ui.segment(new String[]{"5 с", "10 с", "20 с", "30 с", "60 с"}, gi, new Ui.IntCb() { public void on(int v) {
                    if (cfgLocked()) return;
                    mPrefs.edit().putInt(BridgeService.K_TTS_OVER_GAP, gapv[v]).apply(); BridgeService.TTS_OVER_GAP = gapv[v];
                }}));
            markDep(g, BridgeService.K_TTS_OVER_GAP);
            ui.row(g, "Превышение только в зоне камер", "Вне камер превышение молчит; зона — пока Yango показывает «Камера контроля скорости»",
                ui.toggle(mPrefs.getBoolean(BridgeService.K_TTS_CAM, false), new Ui.BoolCb() { public boolean on(boolean v) {
                    mPrefs.edit().putBoolean(BridgeService.K_TTS_CAM, v).apply(); BridgeService.TTS_CAM = v; apply(); applyDeps(); return true; }}));
            markDep(g, BridgeService.K_TTS_CAM);
            final int[] winv = {300, 500, 700};
            int wi = 1; int curW = mPrefs.getInt(BridgeService.K_TTS_CAM_WIN, 500);
            for (int i = 0; i < winv.length; i++) if (winv[i] == curW) wi = i;
            ui.row(g, "Окно зоны камеры для лимитов 80+", "За сколько метров до камеры следить при лимите 80 и скорости выше 80; для 60–70: 300 м, 40–50: 200 м, 20–30: 120 м",
                ui.segment(new String[]{"300 м", "500 м", "700 м"}, wi, new Ui.IntCb() { public void on(int v) {
                    if (cfgLocked()) return;
                    mPrefs.edit().putInt(BridgeService.K_TTS_CAM_WIN, winv[v]).apply(); BridgeService.TTS_CAM_WIN = winv[v];
                }}));
            markDep(g, BridgeService.K_TTS_CAM_WIN);
            advRow(g);
            camStepper(g, "Окно камеры при лимите 20–30", "м до камеры", BridgeService.K_TTS_CAM_W30, 120, 50, 500, 10, "м");
            camStepper(g, "Окно камеры при лимите 40–50", "м до камеры", BridgeService.K_TTS_CAM_W50, 200, 50, 500, 10, "м");
            camStepper(g, "Окно камеры при лимите 60–70", "м до камеры", BridgeService.K_TTS_CAM_W70, 300, 50, 800, 10, "м");
            camStepper(g, "Запас времени до камеры", "с; окно не меньше пути за это время на текущей скорости", BridgeService.K_TTS_CAM_REACH, 5, 0, 15, 1, "с");
            mGuLock.add(g);
            left.addView(g); gap(left);

            // ---------- Ближний режим манёвров
            g = ui.group("Ближний режим манёвров");
            ui.row(g, "Считать дистанцию до манёвра самим", "Вблизи манёвра точнее, чем данные Yango",
                ui.toggle(mPrefs.getBoolean(BridgeService.K_NEAR_ON, true), new Ui.BoolCb() { public boolean on(boolean v) {
                    mPrefs.edit().putBoolean(BridgeService.K_NEAR_ON, v).apply(); BridgeService.NEAR_ON = v; applyDeps(); return true;
                }}));
            final Ui.Stepper ds = ui.stepper(signed(mPrefs.getInt(BridgeService.K_DIST_OFS, 0)) + " м", null, null);
            ui.row(g, "Поправка дистанции", "При входе в последние 200 м: Yango 200 − 30 = 170", stepperView(ds.view, new Runnable() { public void run() {
                int c = Math.max(-150, mPrefs.getInt(BridgeService.K_DIST_OFS, 0) - 10);
                mPrefs.edit().putInt(BridgeService.K_DIST_OFS, c).apply(); BridgeService.HUD_DIST_OFS = c;
                ds.value.setText(signed(c) + " м");
            }}, new Runnable() { public void run() {
                int c = Math.min(100, mPrefs.getInt(BridgeService.K_DIST_OFS, 0) + 10);
                mPrefs.edit().putInt(BridgeService.K_DIST_OFS, c).apply(); BridgeService.HUD_DIST_OFS = c;
                ds.value.setText(signed(c) + " м");
            }}));
            markDep(g, BridgeService.K_DIST_OFS);
            final Ui.Stepper ts = ui.stepper(Math.max(50, Math.min(350, mPrefs.getInt(BridgeService.K_NEAR_THR, 200))) + " м", null, null);
            ui.row(g, "Включать, когда до манёвра меньше", "50–350 м, шаг 50", stepperView(ts.view, new Runnable() { public void run() {
                int c = Math.max(50, Math.min(350, mPrefs.getInt(BridgeService.K_NEAR_THR, 200)) - 50);
                mPrefs.edit().putInt(BridgeService.K_NEAR_THR, c).apply(); BridgeService.NEAR_THR_M = c;
                ts.value.setText(c + " м");
            }}, new Runnable() { public void run() {
                int c = Math.min(350, Math.max(50, mPrefs.getInt(BridgeService.K_NEAR_THR, 200)) + 50);
                mPrefs.edit().putInt(BridgeService.K_NEAR_THR, c).apply(); BridgeService.NEAR_THR_M = c;
                ts.value.setText(c + " м");
            }}));
            markDep(g, BridgeService.K_NEAR_THR);
            advRow(g);
            final Ui.Stepper cs = ui.stepper(signed(mPrefs.getInt(BridgeService.K_NEAR_COEF, 0)) + " %", null, null);
            ui.row(g, "Коэффициент пути", "−6: считать на 6 % меньше пройденного (приборка завышает скорость)", stepperView(cs.view, new Runnable() { public void run() {
                int c = Math.max(-30, mPrefs.getInt(BridgeService.K_NEAR_COEF, 0) - 1);
                mPrefs.edit().putInt(BridgeService.K_NEAR_COEF, c).apply(); BridgeService.NEAR_COEF_PCT = c;
                cs.value.setText(signed(c) + " %");
            }}, new Runnable() { public void run() {
                int c = Math.min(30, mPrefs.getInt(BridgeService.K_NEAR_COEF, 0) + 1);
                mPrefs.edit().putInt(BridgeService.K_NEAR_COEF, c).apply(); BridgeService.NEAR_COEF_PCT = c;
                cs.value.setText(signed(c) + " %");
            }}));
            markDep(g, BridgeService.K_NEAR_COEF);
            advRow(g);
            final int[] zh = {2, 3, 5, 7, 10};
            int zi = 2; int curZ = mPrefs.getInt(BridgeService.K_NEAR_ZERO_S, 5);
            for (int i = 0; i < zh.length; i++) if (zh[i] == curZ) zi = i;
            ui.row(g, "Сколько держать «0 м» после манёвра", "потом HUD гаснет до нового манёвра",
                ui.segment(new String[]{"2 с", "3 с", "5 с", "7 с", "10 с"}, zi, new Ui.IntCb() { public void on(int v) {
                    mPrefs.edit().putInt(BridgeService.K_NEAR_ZERO_S, zh[v]).apply();
                    BridgeService.NEAR_ZERO_S = zh[v];
                }}));
            markDep(g, BridgeService.K_NEAR_ZERO_S);
            advRow(g);
            ui.row(g, "Плавный отсчёт метров до манёвра", "Вблизи манёвра дистанция на HUD уменьшается по метру, а не скачками по 10 м (как в штатной «Карте»)", ui.toggle(mPrefs.getBoolean(BridgeService.K_X_NEAR1M, false), new Ui.BoolCb() { public boolean on(boolean v) {
                    mPrefs.edit().putBoolean(BridgeService.K_X_NEAR1M, v).apply(); BridgeService.X_NEAR1M = v; apply(); return true; }}));
            markDep(g, BridgeService.K_X_NEAR1M);
            mGuLock.add(g);
            left.addView(g); gap(left);

            // ---------- Опыты ближнего режима (выкл. по умолчанию)
            g = ui.group("Опыты ближнего режима");
            g.addView(ui.text("Выключены по умолчанию. Подтяжка работает только при «Считать дистанцию до манёвра самим».", 16, ui.warn, false));
            ui.row(g, "Подтягивать дистанцию к Yango (опыт)", "Если Yango показывает меньше нашей оценки, приравниваем вниз (стоим: разница от 3 м, едем: от 8 м, держится 0,7 с). Вверх не растёт", ui.toggle(mPrefs.getBoolean(BridgeService.K_X_SNAPDN, false), new Ui.BoolCb() { public boolean on(boolean v) {
                    mPrefs.edit().putBoolean(BridgeService.K_X_SNAPDN, v).apply(); BridgeService.X_SNAPDN = v; apply(); applyDeps(); return true; }}));
            markDep(g, BridgeService.K_X_SNAPDN);
            ui.row(g, "Подтяжка к Yango и на ходу (опыт)", "Работает вместе с «Подтягивать»: на ходу порог 3 м вместо 8 м, держится 0,5 с. Только вниз, если Yango меньше нашей расчётной", ui.toggle(mPrefs.getBoolean(BridgeService.K_X_SNAPMOVE, false), new Ui.BoolCb() { public boolean on(boolean v) {
                    mPrefs.edit().putBoolean(BridgeService.K_X_SNAPMOVE, v).apply(); BridgeService.X_SNAPMOVE = v; apply(); return true; }}));
            markDep(g, BridgeService.K_X_SNAPMOVE);
            ui.row(g, "Подтяжка с поправкой дистанции (опыт)", "Работает вместе с «Подтягивать»: подтягиваем не до значения Yango, а до Yango плюс «Поправка дистанции» (как при входе в ближний режим)", ui.toggle(mPrefs.getBoolean(BridgeService.K_X_SNAPOFS, false), new Ui.BoolCb() { public boolean on(boolean v) {
                    mPrefs.edit().putBoolean(BridgeService.K_X_SNAPOFS, v).apply(); BridgeService.X_SNAPOFS = v; apply(); return true; }}));
            markDep(g, BridgeService.K_X_SNAPOFS);
            ui.row(g, "Чаще снимать экран у манёвра (опыт)", "Когда до манёвра ≤250 м: снимок без паузы (темп задаёт screencap), на стоянке не реже 1 с вместо 3 с. Больше нагрузка и нагрев бокса", ui.toggle(mPrefs.getBoolean(BridgeService.K_X_FASTSCAN, false), new Ui.BoolCb() { public boolean on(boolean v) {
                    mPrefs.edit().putBoolean(BridgeService.K_X_FASTSCAN, v).apply(); BridgeService.X_FASTSCAN = v; apply(); return true; }}));
            mGuLock.add(g);
            left.addView(g); advGroup(g, gap(left));
        }

        // ---------- Виджет
        g = ui.group("Виджет");
        mWidgetToggle = ui.toggle(mPrefs.getBoolean(BridgeService.K_OVERLAY, false), new Ui.BoolCb() { public boolean on(boolean v) { boolean r = setOverlay(v); applyDeps(); return r; }});
        ui.row(g, "Виджет поверх окон", "Маленькое окно со статусом; тащится пальцем, тап открывает приложение", mWidgetToggle);
        ui.row(g, "Размер", null,
            ui.segment(new String[]{"Точка", "Малый", "Средний", "Крупный"}, mPrefs.getInt(BridgeService.K_OVL_SIZE, 1), new Ui.IntCb() { public void on(int v) {
                mPrefs.edit().putInt(BridgeService.K_OVL_SIZE, v).apply();
            }}));
        markDep(g, BridgeService.K_OVL_SIZE);
        final Ui.Stepper as = ui.stepper(mPrefs.getInt(BridgeService.K_OVL_ALPHA, 80) + " %", null, null);
        ui.row(g, "Непрозрачность", "30–100 %", stepperView(as.view, new Runnable() { public void run() {
            int c = Math.max(30, mPrefs.getInt(BridgeService.K_OVL_ALPHA, 80) - 10);
            mPrefs.edit().putInt(BridgeService.K_OVL_ALPHA, c).apply(); as.value.setText(c + " %");
        }}, new Runnable() { public void run() {
            int c = Math.min(100, mPrefs.getInt(BridgeService.K_OVL_ALPHA, 80) + 10);
            mPrefs.edit().putInt(BridgeService.K_OVL_ALPHA, c).apply(); as.value.setText(c + " %");
        }}));
        markDep(g, BridgeService.K_OVL_ALPHA);
        ui.row(g, "Показывать спутники", null,
            ui.toggle(mPrefs.getBoolean(BridgeService.K_OVL_SATS, true), new Ui.BoolCb() { public boolean on(boolean v) {
                mPrefs.edit().putBoolean(BridgeService.K_OVL_SATS, v).apply(); return true; }}));
        markDep(g, BridgeService.K_OVL_SATS);
        ui.row(g, "Показывать координаты и точность", null,
            ui.toggle(mPrefs.getBoolean(BridgeService.K_OVL_COORD, false), new Ui.BoolCb() { public boolean on(boolean v) {
                mPrefs.edit().putBoolean(BridgeService.K_OVL_COORD, v).apply(); return true; }}));
        markDep(g, BridgeService.K_OVL_COORD);
        ui.row(g, "Какую скорость показывать", "Истинная — с CAN машины без увеличения (по умолчанию); «Как приборка» — по формуле приборки. Без CAN показывается скорость GPS",
            ui.segment(new String[]{"Истинная", "Как приборка"}, "CLUSTER".equals(mPrefs.getString(BridgeService.K_OVL_SPD, "TRUE")) ? 1 : 0, new Ui.IntCb() { public void on(int v) {
                mPrefs.edit().putString(BridgeService.K_OVL_SPD, v == 1 ? "CLUSTER" : "TRUE").apply(); BridgeService.OVL_SPD = v == 1 ? "CLUSTER" : "TRUE";
            }}));
        markDep(g, BridgeService.K_OVL_SPD);
        ui.row(g, "Разрешение «поверх других приложений»", null,
            ui.button("Открыть", false, new Runnable() { public void run() { askOverlayPerm(); }}));
        right.addView(g); gap(right);

        // ---------- Watchdog и GNSS
        g = ui.group("Watchdog и GNSS");
        mWdLive = ui.text("", 20, ui.tx, false);
        mWdLive.setPadding(ui.d(30), ui.d(8), ui.d(30), ui.d(8));
        g.addView(mWdLive);
        ui.row(g, "Перезапустить GNSS", "Переподписка на спутники и запрос времени/XTRA у системы. Без root, на этом устройстве",
            ui.button("Перезапустить", false, new Runnable() { public void run() {
                toast(BridgeService.forceGnssNow() ? "GNSS перезапускается" : "Сервис не запущен"); }}));
        right.addView(g); advGroup(g, gap(right));

        // ---------- Система
        g = ui.group("Система");
        ui.row(g, "Тема", "Авто: ночью тёмная",
            ui.segment(new String[]{"Авто", "Светлая", "Тёмная"}, indexOf(new String[]{"AUTO", "LIGHT", "DARK"}, mPrefs.getString(BridgeService.K_THEME, "AUTO")), new Ui.IntCb() { public void on(int v) {
                mPrefs.edit().putString(BridgeService.K_THEME, new String[]{"AUTO", "LIGHT", "DARK"}[v]).apply();
                recreate();
            }}));
        mChecklistSummary = ui.tag("", Ui.OK);
        ui.row(g, "Всё ли готово к работе", "Разрешения и настройки системы", mChecklistSummary);
        mChecklistBox = ui.vbox();
        g.addView(mChecklistBox);
        ui.row(g, "Настройки локации", null, ui.button("Открыть", false, new Runnable() { public void run() {
            startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)); }}));
        ui.row(g, "Настройки разработчика", mGu ? "Пункты для разработчиков" : "Выбор приложения для подмены координат", mGu ? null : needMockApp(), ui.button("Открыть", false, new Runnable() { public void run() {
            try { startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)); }
            catch (Exception e) { toast("Откройте «Для разработчиков» вручную"); } }}));
        g.addView(ui.text("Переключатели «Расширенные» и «Отладка» теперь в верхней полосе, рядом с «Закрыть окно».", 16, ui.mut, false));
        ui.row(g, "Батарея без ограничений", "Чтобы система не усыпляла приложение", ui.button("Открыть", false, new Runnable() { public void run() {
            try { startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); }
            catch (Exception e) { toast("Настройка недоступна"); } }}));
        right.addView(g); gap(right);

        applyGuLock(); applyDeps(); renderCfgState(); applyAdv();
        return scroll(cols);
    }

    private Ui.Toggle mWidgetToggle;
    private TextView mWdLive;

    private static String ago(long ms) {
        if (ms < 0) return "—";
        long s = ms / 1000;
        return s < 90 ? s + " с назад" : (s / 60) + " мин назад";
    }

    /** Коротко: что с GNSS этого устройства (для карточки и настроек). */
    private String ownGnssLine() {
        long fa = BridgeService.ownFixAgeS();
        String fix = fa < 0 ? "фикса ещё не было" : (fa < 3 ? "фикс есть" : "нет фикса " + fa + " с");
        return "GNSS: в фиксе " + BridgeService.OWN_USED + " из " + BridgeService.OWN_VIEW + " · " + fix;
    }

    private String wdText() {
        long now = SystemClock.elapsedRealtime();
        StringBuilder b = new StringBuilder();
        b.append(mGu ? "Это ГУ" : "Это бокс").append('\n');
        if (!mGu) {
            boolean sink = mPrefs.getBoolean(BridgeService.K_SINK, false);
            b.append("Режим источника: ").append(mPrefs.getString(BridgeService.K_SRC_MODE, "AUTO"))
             .append(" (арбитр ").append(mPrefs.getString(BridgeService.K_ARB_MODE, "HU")).append(")\n");
            b.append("Сейчас: ").append(!sink ? "приёмник выключен" : BridgeService.MOCK_ACTIVE ? "координаты ГУ (машина)" : "GPS бокса").append('\n');
            long ra = BridgeService.REASON_AT == 0 ? -1 : System.currentTimeMillis() - BridgeService.REASON_AT;
            b.append("Причина: ").append(BridgeService.REASON).append(ra < 0 ? "" : " (" + ago(ra) + ")").append('\n');
            long pk = BridgeService.LAST_PKT_MS == 0 ? -1 : now - BridgeService.LAST_PKT_MS;
            b.append("Координаты от ГУ: ").append(pk < 0 ? "не приходили" : ago(pk))
             .append(" · спутников ").append(BridgeService.CAR_SATS < 0 ? "?" : BridgeService.CAR_SATS + "/" + BridgeService.CAR_VIEW).append('\n');
            if (BridgeService.GU_ST_RT == 0) b.append("GNSS ГУ: состояние не получено (нужна версия 3.6 на ГУ)\n");
            else {
                long ga = now - BridgeService.GU_ST_RT;
                b.append("GNSS ГУ: в фиксе ").append(BridgeService.GU_USED).append(" из ").append(BridgeService.GU_VIEW)
                 .append(" · ").append(BridgeService.GU_FIX_AGE_S < 0 ? "фикса не было" : BridgeService.GU_FIX_AGE_S < 3 ? "фикс есть" : "нет фикса " + BridgeService.GU_FIX_AGE_S + " с")
                 .append(" · перезапусков ").append(BridgeService.GU_KICKS)
                 .append(BridgeService.GU_PROV_ON ? "" : " · GPS ВЫКЛЮЧЕН в системе")
                 .append(" (данные ").append(ago(ga)).append(")\n");
            }
            b.append("GNSS бокса: ");
        } else b.append("GNSS ГУ: ");
        long fa = BridgeService.ownFixAgeS();
        long sa = BridgeService.OWN_STATUS_RT == 0 ? -1 : now - BridgeService.OWN_STATUS_RT;
        b.append("в фиксе ").append(BridgeService.OWN_USED).append(" из ").append(BridgeService.OWN_VIEW)
         .append(" · ").append(fa < 0 ? "фикса не было" : fa < 3 ? "фикс есть" : "нет фикса " + fa + " с")
         .append(String.format(Locale.US, " · C/N0 %.0f", BridgeService.OWN_CN0))
         .append(BridgeService.GPS_PROV_ON ? "" : " · GPS ВЫКЛЮЧЕН в системе").append('\n');
        b.append("Статус спутников обновлялся: ").append(sa < 0 ? "ни разу" : ago(sa)).append('\n');
        b.append("Watchdog: перезапусков ").append(BridgeService.GNSS_KICKS)
         .append(BridgeService.WD_KICK_RT == 0 ? "" : ", последний " + ago(now - BridgeService.WD_KICK_RT)).append('\n');
        b.append("Последнее действие: ").append(BridgeService.WD_ACTION).append('\n');
        b.append("Время/XTRA: ").append(BridgeService.WD_EXTRA);
        return b.toString();
    }

    private LinearLayout stepperView(LinearLayout stepperRoot, final Runnable minus, final Runnable plus) {
        // первый и последний дочерние элементы степпера — кнопки − и +
        stepperRoot.getChildAt(0).setOnClickListener(new View.OnClickListener() { public void onClick(View v) { minus.run(); }});
        stepperRoot.getChildAt(2).setOnClickListener(new View.OnClickListener() { public void onClick(View v) { plus.run(); }});
        return stepperRoot;
    }

    private static int indexOf(String[] a, String s) {
        for (int i = 0; i < a.length; i++) if (a[i].equals(s)) return i;
        return 0;
    }
    private static String signed(int v) { return (v > 0 ? "+" : "") + v; }

    private boolean setDebug(boolean on) {
        SharedPreferences.Editor e = mPrefs.edit().putBoolean(BridgeService.K_DEBUG, on);
        if (!on) e.putBoolean(BridgeService.K_SCAP, false).putLong(BridgeService.K_DEBUG_UNTIL, 0);
        e.apply();
        BridgeService.DEBUG_ON = on; Dbg.enabled = on;
        if (!on) { BridgeService.SCAP_ON = false; }
        apply();
        updateNavDebug();
        if (!on && mPage == PAGE_DEBUG) showPage(PAGE_SETTINGS);
        return true;
    }

    // ------------------------------------------------------------------ экран «Для отладки»

    private View buildDebugPage() {
        LinearLayout page = ui.vbox();

        mDebugBody = ui.hbox();
        LinearLayout leftCol = ui.vbox();
        LinearLayout g = ui.group("Инструменты");
        ui.row(g, "Сбор кадров экрана", "Занимает диск", mGu ? null : new View[]{ ui.need("Спец. возможности на боксе", false) },
            ui.toggle(mPrefs.getBoolean(BridgeService.K_SCAP, false), new Ui.BoolCb() { public boolean on(boolean v) {
                mPrefs.edit().putBoolean(BridgeService.K_SCAP, v).apply();
                BridgeService.SCAP_ON = v && mPrefs.getBoolean(BridgeService.K_DEBUG, false); apply(); return true; }}));
        final long[] offs = {0, 30 * 60000L, 60 * 60000L};
        ui.row(g, "Выключить отладку само", "Чтобы не забыть",
            ui.segment(new String[]{"Не выключать", "Через 30 мин", "Через час"}, 0, new Ui.IntCb() { public void on(int v) {
                mPrefs.edit().putLong(BridgeService.K_DEBUG_UNTIL, offs[v] == 0 ? 0 : System.currentTimeMillis() + offs[v]).apply(); }}));
        ui.row(g, "Журнал", "Копировать в буфер или очистить окно", hboxOf(
            ui.button("Копировать", false, new Runnable() { public void run() {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && mStatus != null) { cm.setPrimaryClip(ClipData.newPlainText("navtbox-log", mStatus.getText())); toast("Скопировано"); } }}),
            ui.button("Очистить", false, new Runnable() { public void run() { mStatus.setText(""); }})));
        leftCol.addView(g);

        if (!mGu) {
            gap(leftCol);
            LinearLayout nb = ui.group("Мост x7_gps");
            nb.addView(ui.text("Пишет фикс ГУ (раз в секунду, только свежий, до 25 м, от 4 спутников) в x7_gps. Работает при источнике «x7_gps». Root не нужен: приложение пишет в сокет само. Если на боксе стоит необязательный root-демон gpsbridge (инструкция в docs/gpsbridge), фикс идёт через него, на ходу ровнее.", 16, ui.warn, false));
            ui.row(nb, "Скорость в мосте", "Как есть: скорость пакета ГУ (по умолчанию). CAN: истинная скорость машины без сглаживания. Приборка: CAN по таблице приборки (включайте только если на ГУ выключено «Скорость в навигаторе как на приборке», иначе поправка удвоится). Скорость CAN идёт, только если на ГУ источник скорости «С машины (CAN)». Курс не меняется",
                ui.segment(new String[]{"Как есть", "CAN", "Приборка"}, mPrefs.getInt(BridgeService.K_NMEA_SPD, 0), new Ui.IntCb() { public void on(int v) {
                    mPrefs.edit().putInt(BridgeService.K_NMEA_SPD, v).apply(); BridgeService.NMEA_SPD = v; apply(); }}));
            mNmeaStatus = ui.text(nmeaStatusLine(), 16, ui.warn, false);
            nb.addView(mNmeaStatus);
            leftCol.addView(nb);
        }

        if (mGu) {
            gap(leftCol);
            LinearLayout can = ui.group("Тест HUD (только дисплей)");
            ui.row(can, "Тест шкалы дистанции HUD", "Следующая пара (unit, значение)", ui.button("Дальше", false, new Runnable() { public void run() {
                final int[][] t = {{2,1400},{2,2300},{2,2400},{2,3000},{2,6000},{2,12000},{2,23000},
                                   {2,140},{2,230},{2,300},{2,600},{2,1200},{1,100},{1,50}};
                if (mTestHud == null) { mTestHud = new HudOut(); mTestHud.init(MainActivity.this); }
                int[] p = t[mTestIdx % t.length]; mTestIdx++;
                String r = mTestHud.testDist(p[0], p[1]);
                toast(r); mStatus.append("\n" + r); }}));
            can.addView(ui.text("Журнал приборки работает только при включённой отладке и идущем ведении.", 16, ui.warn, false));
            ui.row(can, "Журнал реакции приборки", "Только чтение: кадры ICM и отметки передач в icmtrace.txt", null,
                ui.toggle(mPrefs.getBoolean(BridgeService.K_EXP_TRACE, false), new Ui.BoolCb() { public boolean on(boolean v) {
                    mPrefs.edit().putBoolean(BridgeService.K_EXP_TRACE, v).apply(); HudOut.EXP_TRACE = v && BridgeService.DEBUG_ON; apply(); return true; }}));
            leftCol.addView(can);
        }
        LinearLayout.LayoutParams lc = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 40f);
        mDebugBody.addView(scroll(leftCol), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 40f));

        mStatus = new TextView(this);
        mStatus.setTypeface(Typeface.MONOSPACE);
        mStatus.setTextColor(0xFF00E676);
        mStatus.setBackgroundColor(0xFF101010);
        mStatus.setPadding(ui.d(16), ui.d(16), ui.d(16), ui.d(16));
        mStatus.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.d(14));
        ScrollView logSv = new ScrollView(this);
        logSv.addView(mStatus);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 60f);
        rp.leftMargin = ui.d(18);
        mDebugBody.addView(logSv, rp);
        page.addView(mDebugBody, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    private LinearLayout hboxOf(View... vs) {
        LinearLayout h = ui.hbox();
        for (int i = 0; i < vs.length; i++) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui.d(56));
            if (i > 0) p.leftMargin = ui.d(10);
            h.addView(vs[i], p);
        }
        return h;
    }

    // ------------------------------------------------------------------ подсказки

    private void showHookHelp() {
        boolean act = hookAlive();
        new android.app.AlertDialog.Builder(this)
            .setTitle("Скрытие подмены от Yango")
            .setMessage("Состояние: " + (act ? "хук АКТИВЕН" : "хук НЕ активен")
                + "\n\nБез него Yango через несколько секунд отбрасывает подменные локации и показывает 0 или скорость от вышки."
                + "\n\nКак включить (бокс с root, Vector/LSPosed):\n1) Откройте Vector → Модули → «GS8 Nav TBox» → включить."
                + "\n2) В области действия отметьте только Yango (com.yango.maps.android)."
                + "\n3) Закройте Yango (остановить) и откройте снова: через несколько секунд статус станет «АКТИВЕН»."
                + "\n\nВыключается там же. Значения координат и скорости хук не меняет, только флаг mock внутри Yango.")
            .setPositiveButton("OK", null).show();
    }

    private void showStrelkaHelp() {
        new android.app.AlertDialog.Builder(this)
            .setTitle("Стрелка и скорость от машины")
            .setMessage("Стрелка игнорирует локации от mock-провайдера (так подаётся GPS машины), поэтому скорость в ней не показывается — видны прочерки.\n\n"
                + "Решение: в Стрелке откройте «Другие устройства» и включите «Внешний GPS», затем перезапустите службу Стрелки.\n\n"
                + "Галочка «Внешний GPS» скрыта, пока в настройках Стрелки нет ключа settings_Mock=1. Его добавляют один раз правкой под root. После этого скорость в Стрелке работает, и видеть галочку в её меню не обязательно. Если скорость в Стрелке уже идёт, ничего делать не нужно.")
            .setPositiveButton("Открыть Стрелку", new android.content.DialogInterface.OnClickListener() { public void onClick(android.content.DialogInterface d, int w) {
                Intent li = getPackageManager().getLaunchIntentForPackage("com.ivolk.StrelkaGPS");
                if (li != null) startActivity(li); else toast("Стрелка не установлена");
            }})
            .setNegativeButton("Закрыть", null)
            .show();
    }

    // ------------------------------------------------------------------ разрешения

    private void askOverlayPerm() {
        if (OverlayWidget.canShow(this)) { toast("Разрешение уже есть"); return; }
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:" + getPackageName()));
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
        // файл голоса Leah (Karta) на ГУ лежит на /sdcard: без права чтения встроенный движок не заговорит
        if (android.os.Build.VERSION.SDK_INT < 33 && HudOut.hasMeter(this)
                && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_PERM);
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

    // v3.21: на ГУ, пока экран открыт, служба держит свой GNSS, чтобы «Статус GNSS» и скорость жили при выключенном мосте.
    // При уходе с экрана служба сама остановится, если больше ничего не включено.
    private void pokeService() {
        Intent i = new Intent(this, BridgeService.class);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i); else startService(i);
        } catch (Exception ignore) {}
    }

    @Override protected void onResume() {
        super.onResume(); mUi.post(mTick);
        if (mGu && !BridgeService.UI_KEEP) { BridgeService.UI_KEEP = true; pokeService(); }
    }
    @Override protected void onPause()  {
        super.onPause();  mUi.removeCallbacks(mTick);
        if (mGu && BridgeService.UI_KEEP) { BridgeService.UI_KEEP = false; if (BridgeService.RUNNING) pokeService(); }
    }

    private boolean hookAlive() {
        long t = BridgeService.HOOK_SEEN_MS;
        return t > 0 && System.currentTimeMillis() - t < 20000;
    }

    // ------------------------------------------------------------------ обновление раз в секунду

    private void render() {
        if (ui == null || mCards[0] == null) return;
        boolean dbgOn = mPrefs.getBoolean(BridgeService.K_DEBUG, false);
        long until = mPrefs.getLong(BridgeService.K_DEBUG_UNTIL, 0);
        if (dbgOn && until > 0 && System.currentTimeMillis() > until) { setDebug(false); mDebugToggle.set(false); dbgOn = false; }

        if (mHookTag != null) {
            boolean a = hookAlive();
            mHookTag.setText(a ? "✓ Активен" : "! Не подтверждён");
            mHookTag.setTextColor(ui.levelColor(a ? Ui.OK : Ui.WARN));
            mHookTag.setBackground(ui.shape(ui.mix(ui.levelColor(a ? Ui.OK : Ui.WARN), ui.card, 0.16f), 14, 0));
        }
        if (mGu) {
            boolean lk = RemoteCfg.locked(mPrefs);
            mTitle.setText("GS8 Nav TBox · v" + appVersion() + " · это ГУ" + (lk ? " · Управляется с Бокса" : ""));
            if (RemoteCfg.GU_LAST_CMD_MS != mSeenCmd) {   // бокс поменял настройки: перерисовать экран с новыми значениями
                mSeenCmd = RemoteCfg.GU_LAST_CMD_MS;
                int vis = mPages[PAGE_SETTINGS].getVisibility();
                mContent.removeView(mPages[PAGE_SETTINGS]);
                mPages[PAGE_SETTINGS] = buildSettingsPage();
                mPages[PAGE_SETTINGS].setVisibility(vis);
                mContent.addView(mPages[PAGE_SETTINGS], new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                if (mPills[1] != null) { mPills[1].set(pillState(1)); mPills[2].set(pillState(2)); }
            }
            renderCfgState();
        } else { renderRemote(); renderGuState(); }
        if (mNmeaStatus != null && mPage == PAGE_DEBUG) mNmeaStatus.setText(nmeaStatusLine());
        if (mPage == PAGE_STATUS) renderStatus();
        if (mPage == PAGE_SETTINGS) renderChecklist();
        if (mPage == PAGE_DEBUG) {
            if (dbgOn) mStatus.setText(buildLog());
        }
    }

    /** persist.origin_car.gps без root: «1» — включён Original vehicle GPS; null — прочитать не удалось. */
    private static String sysProp(String key) {
        try {
            Class<?> c = Class.forName("android.os.SystemProperties");
            return (String) c.getMethod("get", String.class, String.class).invoke(null, key, "");
        } catch (Throwable t) { return null; }
    }
    private String oemGpsNote() {
        String v = sysProp("persist.origin_car.gps");
        if (v == null || v.isEmpty()) return "";
        return "1".equals(v) ? " (сейчас включён)" : " (сейчас выключен)";
    }
    /** Подпись карточки «Координаты» на боксе: реальный источник фикса, а не только mock. */
    private String coordSrcLabel() {
        if (BridgeService.LOC_OUT == BridgeService.LOC_X7) return "ГУ (x7_gps)";
        if (BridgeService.LOC_OUT == BridgeService.LOC_BOX) return "GNSS бокса";
        return "Свои, бокса";
    }

    private String nmeaStatusLine() {
        long last = NmeaBridge.lastSentRt;
        return "Мост NMEA: " + NmeaBridge.state + " · путь: " + NmeaBridge.route + " · отправлено " + NmeaBridge.sent + (NmeaBridge.spdNote.isEmpty() ? "" : " · " + NmeaBridge.spdNote)
            + (last > 0 ? " · последняя " + fmtAge(SystemClock.elapsedRealtime() - last) : "")
            + "\nИсточник фиксов gps-провайдера: " + BridgeService.GPS_SRC_NOTE
            + (BridgeService.GPS_SRC_RT > 0 ? " · последний " + fmtAge(SystemClock.elapsedRealtime() - BridgeService.GPS_SRC_RT) : "");
    }

    /** Дольше «свежих» 3 с, но короче этого порога, связь с ГУ показываем как «Пауза», а не «Нет». */
    private static final long LINK_PAUSE_MS = 8000;

    private void renderStatus() {
        boolean src = mPrefs.getBoolean(BridgeService.K_SRC, false);
        boolean sink = mPrefs.getBoolean(BridgeService.K_SINK, false);
        boolean car = BridgeService.MOCK_ACTIVE;
        long now = SystemClock.elapsedRealtime();
        long pktAge = BridgeService.LAST_PKT_MS == 0 ? -1 : now - BridgeService.LAST_PKT_MS;
        // связь с ГУ: свежим считаем и служебный пакет GS1 (он идёт и без фикса GNSS на ГУ)
        long linkAge = BridgeService.GU_ST_RT == 0 ? pktAge : (pktAge < 0 ? now - BridgeService.GU_ST_RT : Math.min(pktAge, now - BridgeService.GU_ST_RT));
        boolean hud = mPrefs.getBoolean(BridgeService.K_HUD, false);

        // баннер
        int lvl; String t, s;
        if (!BridgeService.RUNNING || (!src && !sink)) {
            lvl = Ui.OFF; t = "Мост выключен"; s = mGu ? "Включите передачу координат на бокс в таблетках ниже" : "Включите приёмник координат в таблетках ниже";
        } else if (mGu) {
            boolean sending = BridgeService.SRC_SENT > 0;
            boolean beat = BridgeService.HB_SENT > 0;
            lvl = (sending || beat) ? Ui.OK : Ui.WARN;
            t = sending ? "ГУ передаёт координаты на бокс" : beat ? "На бокс шлём состояние, ждём фикс GNSS" : "Ждём связи с боксом";
            s = (hud ? "манёвры идут на приборную панель" : "вывод манёвров на HUD выключен") + " · послано пакетов " + BridgeService.SRC_SENT;
        } else if (car) {
            lvl = Ui.OK; t = "Навигатор получает координаты машины";
            s = "Всё работает · связь с ГУ " + fmtAge(pktAge);
        } else {
            lvl = Ui.WARN; t = "Сейчас используется GPS бокса";
            s = BridgeService.REASON == null || BridgeService.REASON.isEmpty() ? "координаты машины не поступают" : BridgeService.REASON;
        }
        mBannerDot.setTextColor(ui.levelColor(lvl));
        mBannerTitle.setText(t); mBannerSub.setText(s);
        mBanner.setBackground(lvl == Ui.OFF ? ui.shape(ui.card, 24, ui.line) : ui.shape(ui.mix(ui.levelColor(lvl), ui.card, 0.16f), 24, ui.levelColor(lvl)));

        // 0 связь
        if (mGu) {
            boolean beatOk = BridgeService.SRC_SENT > 0 || BridgeService.HB_SENT > 0;
            ui.setStat(mCards[0], src ? (beatOk ? Ui.OK : Ui.WARN) : Ui.OFF,
                src ? (BridgeService.SRC_SENT > 0 ? "Идёт" : beatOk ? "Идёт, без фикса" : "Ждём") : "Выкл", null,
                "адресат: " + (BridgeService.PEER.isEmpty() ? "поиск (broadcast)" : BridgeService.PEER));
        } else {
            boolean fresh = linkAge >= 0 && linkAge < 6000;   // GS1 идёт раз в 4 с
            // Скан Wi-Fi на ГУ (каждые ~20 с) занимает радио на ~4 с: короткая пауза — не обрыв.
            boolean pause = !fresh && linkAge >= 0 && linkAge < LINK_PAUSE_MS + 3000;
            ui.setStat(mCards[0], !sink ? Ui.OFF : fresh ? Ui.OK : pause ? Ui.WARN : Ui.ERR,
                !sink ? "Выкл" : fresh ? "Есть" : pause ? "Пауза" : "Нет", (fresh || pause) ? fmtAge(linkAge) : null,
                "пакетов от ГУ: " + BridgeService.SINK_RECV);
        }
        // 1 координаты
        String carSats = BridgeService.CAR_SATS < 0 ? "?"
                : BridgeService.CAR_SATS + "/" + (BridgeService.CAR_VIEW < 0 ? "?" : String.valueOf(BridgeService.CAR_VIEW));
        if (mGu) {
            long fa = BridgeService.ownFixAgeS();
            ui.setStat(mCards[1], (fa >= 0 && fa < 5) ? Ui.OK : Ui.WARN, "Со спутников ГУ", null,
                ownGnssLine() + "\nWatchdog: " + BridgeService.GNSS_KICKS + " перезапусков");
        } else {
            ui.setStat(mCards[1], !sink ? Ui.OFF : car ? Ui.OK : Ui.WARN, !sink ? "—" : car ? "С машины" : coordSrcLabel(), null,
                "спутников (фикс/видно): машина " + carSats + " · бокс " + BridgeService.OWN_USED + "/" + BridgeService.OWN_VIEW
                + (BridgeService.CAR_ACC >= 0 ? String.format(Locale.US, " · ±%.0f м", BridgeService.CAR_ACC) : "")
                + (BridgeService.GU_ST_RT != 0 && now - BridgeService.GU_ST_RT < 15000
                    ? "\nГУ: " + BridgeService.GU_USED + "/" + BridgeService.GU_VIEW + (BridgeService.GU_FIX_AGE_S >= 3 ? ", нет фикса " + BridgeService.GU_FIX_AGE_S + " с" : "") : "")
                + (sink ? "\nПочему так: " + BridgeService.REASON : ""));
        }
        // 2 скорость
        float spd = mGu ? BridgeService.EFF_SPD : (car ? BridgeService.CAR_SPD : BridgeService.EFF_SPD);
        String canNote = mGu ? "по GPS ГУ" + ("AUTO_CAN".equals(mPrefs.getString(BridgeService.K_SPEED_SOURCE, "GPS")) ? " · на бокс уходит CAN" : "") : "по GPS";
        ui.setStat(mCards[2], spd >= 0 ? Ui.OK : Ui.OFF, spd >= 0 ? String.format(Locale.US, "%.0f", spd * 3.6f) : "—", "км/ч", canNote);
        // 3 HUD
        if (mGu) {
            boolean avail = HudOut.available;
            ui.setStat(mCards[3], !hud ? Ui.OFF : avail ? Ui.OK : Ui.ERR, !hud ? "Выкл" : avail ? "Идут" : "Нет связи", null,
                "послано манёвров: " + BridgeService.BNAV_TX + (BridgeService.BNAV_MS != 0 ? " · " + BridgeService.BNAV_DIST + " м" : ""));
        } else {
            boolean has = BridgeService.NAV_COUNT > 0;
            ui.setStat(mCards[3], has ? Ui.OK : Ui.OFF, has ? "Идут" : "Нет данных", null,
                has ? "последний: «" + BridgeService.NAV_ACTION + "» через " + BridgeService.NAV_DIST + " м" : "навигатор пока не прислал манёвров");
        }
        // 4 голос
        boolean tts = mPrefs.getBoolean(BridgeService.K_TTS, false);
        ui.setStat(mCards[4], tts ? Ui.OK : Ui.OFF, tts ? "Включены" : "Выключены", null,
            "финиш держится на HUD " + mPrefs.getInt(BridgeService.K_FINISH_HOLD_S, 7) + " с");
        // 5 навигатор
        if (mGu) {
            ui.setStat(mCards[5], BridgeService.BNAV_RX_CNT > 0 ? Ui.OK : Ui.OFF, "Манёвры с бокса", null, "принято: " + BridgeService.BNAV_RX_CNT);
        } else {
            boolean ln = NavNotificationListener.connected;
            String prof = mPrefs.getString(BridgeService.K_NAV_PROFILE, "AUTO");
            ui.setStat(mCards[5], ln ? Ui.OK : Ui.WARN, "AUTO".equals(prof) ? "Авто" : "YANDEX".equals(prof) ? "Yango" : "Другой", null,
                ln ? "повороты берём из уведомлений" : "нет доступа к уведомлениям");
        }
        // таблетки
        for (int i = 0; i < 4; i++) mPills[i].set(pillState(i));
        if (mWidgetToggle != null) mWidgetToggle.set(mPrefs.getBoolean(BridgeService.K_OVERLAY, false));
        updateNavDebug();
        if (mWdLive != null) mWdLive.setText(wdText());
    }

    private void renderChecklist() {
        if (mChecklistBox == null) return;
        mChecklistBox.removeAllViews();
        int bad = 0;
        boolean fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        if (!fine) bad++;
        addCheck("Геолокация", fine, new Runnable() { public void run() { needPerms(); }});
        if (Build.VERSION.SDK_INT >= 29) {
            boolean bg = checkSelfPermission("android.permission.ACCESS_BACKGROUND_LOCATION") == PackageManager.PERMISSION_GRANTED;
            if (!bg) bad++;
            addCheck("Геолокация в фоне («Разрешать всегда»)", bg, new Runnable() { public void run() {
                try { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + getPackageName()))); }
                catch (Exception e) { toast("Откройте настройки приложения"); } }});
        }
        if (mPrefs.getBoolean(BridgeService.K_OVERLAY, false)) {
            boolean ov = OverlayWidget.canShow(this);
            if (!ov) bad++;
            addCheck("Поверх других приложений (для виджета)", ov, new Runnable() { public void run() { askOverlayPerm(); }});
        }
        if (!mGu) {
            boolean ln = NavNotificationListener.connected;
            if (!ln) bad++;
            addCheck("Доступ к уведомлениям (чтение поворотов)", ln, new Runnable() { public void run() {
                try { startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")); } catch (Exception e) { toast("Настройки → Доступ к уведомлениям"); } }});
        }
        mChecklistSummary.setText(bad == 0 ? "✓ Всё готово" : "! Исправить: " + bad);
        int lv = bad == 0 ? Ui.OK : Ui.WARN;
        mChecklistSummary.setTextColor(ui.levelColor(lv));
        mChecklistSummary.setBackground(ui.shape(ui.mix(ui.levelColor(lv), ui.card, 0.16f), 14, 0));
    }

    private void addCheck(String name, boolean ok, final Runnable fix) {
        LinearLayout r = ui.hbox();
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(ui.d(56));
        TextView mark = ui.text(ok ? "✓" : "!", 22, ui.levelColor(ok ? Ui.OK : Ui.WARN), true);
        mark.setMinWidth(ui.d(36));
        r.addView(mark);
        r.addView(ui.text(name, 19, ok ? ui.mut : ui.tx, false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (!ok) r.addView(ui.button("Открыть", false, fix), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui.d(48)));
        mChecklistBox.addView(r);
    }

    private static String fmtAge(long ms) {
        if (ms < 0) return "—";
        return String.format(Locale.US, "%.1f с назад", ms / 1000f);
    }

    /** Подробный журнал — только в режиме отладки. */
    private String buildLog() {
        StringBuilder sb = new StringBuilder();
        sb.append("-- ЖУРНАЛ ПЕРЕКЛЮЧЕНИЙ (последние 40) --\n").append(BridgeService.journal()).append('\n');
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
          .append("  адресат: ").append(BridgeService.PEER.isEmpty() ? "broadcast" : BridgeService.PEER).append('\n');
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
          .append("   TTS: ").append(TtsAnnouncer.status).append(" | ").append(TtsAnnouncer.lastResult).append('\n');
        sb.append("удержание финиша: ").append(mPrefs.getInt(BridgeService.K_FINISH_HOLD_S, 7)).append(" с\n");

        sb.append("\n—— ДИАГ-КАНАЛ ——\n");
        sb.append("diag принято: ").append(BridgeService.DIAG_RX_CNT);
        if (BridgeService.DIAG_RX_MS != 0) sb.append("  (").append((SystemClock.elapsedRealtime() - BridgeService.DIAG_RX_MS) / 1000).append(" c назад)");
        sb.append('\n');
        if (!BridgeService.DIAG_FILE.isEmpty()) sb.append("файл: ").append(BridgeService.DIAG_FILE).append('\n');

        if (Dbg.enabled) sb.append("\n—— ЖУРНАЛ ——\n").append(Dbg.tail(150));
        return sb.toString();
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
