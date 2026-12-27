package com.gs8.navtbox;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;

import com.gs8.navtbox.leahtts.AudioGain;
import com.gs8.navtbox.leahtts.LeahProbe;

import java.util.List;
import java.util.Locale;

/**
 * Озвучка манёвров на ГУ (через штатный/установленный TTS-движок -> динамики машины).
 * Инициализируется на стороне ГУ всегда (чтобы в статусе было видно, какие движки есть
 * и доступен ли русский голос), а произносит — только когда включён тумблер.
 * Дедупликация: один манёвр озвучивается не чаще, чем при смене типа или зоны дистанции.
 */
public class TtsAnnouncer {

    public static final String TAG = "GS8Tts";

    public static volatile boolean available = false;   // движок поднялся
    public static volatile boolean ruOk = false;        // русский язык доступен
    public static volatile String  status = "не инициализирован";

    /** Канал озвучки: MEDIA — USAGE_MEDIA (stream 3, громкость музыки);
     *  GIS — канал навигации ГУ (ATCAudioManager: USAGE_GIS=17, CONTENT_TYPE_GIS=5, STREAM_GIS=11), отдельный ползунок
     *  «навигация»; GIS11 — тот же поток через KEY_PARAM_STREAM=11 без AudioAttributes (запасной способ). */
    public static volatile String channel = "GIS";
    private String initChannel = "GIS";
    /** За сколько метров до манёвра говорить первую фразу (настройка tts_lead_m). Вторая, «у самого манёвра», — на 80 м, если запас больше 150 м. */
    public static volatile int leadM = 300;
    /** Мягкая громкость озвучки, % (10–100); 100 — без ослабления. */
    public static volatile int volume = 100;
    /** Какие манёвры озвучивать: при selOnly — только отмеченные типы (и любые повороты на скорости выше fastKmh, если fastOn); иначе все. */
    public static final int M_UTURN = 1, M_ROUND = 2, M_SHARP = 4, M_TURN = 8, M_SOFT = 16, M_AHEAD = 32, M_FINISH = 64;
    public static volatile boolean selOnly = true, fastOn = true;
    public static volatile int maneuverMask = M_UTURN | M_ROUND | M_SHARP | M_FINISH, fastKmh = 60;

    /** Тип манёвра -> бит категории; 0 — не озвучиваем вообще. */
    static int categoryOf(int tbt) {
        switch (tbt) {
            case NavParsers.TBT_BACK_RIGHT: case NavParsers.TBT_BACK_LEFT: return M_UTURN;
            case NavParsers.TBT_RROUND_RIGHT: case NavParsers.TBT_RROUND_AHEAD: case NavParsers.TBT_RROUND_LEFT:
            case NavParsers.TBT_ENTER_RROUND: case NavParsers.TBT_ENTER_LROUND: return M_ROUND;
            case NavParsers.TBT_SHARP_RIGHT: case NavParsers.TBT_SHARP_LEFT: return M_SHARP;
            case NavParsers.TBT_RIGHT: case NavParsers.TBT_LEFT: return M_TURN;
            case NavParsers.TBT_SOFT_RIGHT: case NavParsers.TBT_SOFT_LEFT: return M_SOFT;
            case NavParsers.TBT_AHEAD: return M_AHEAD;
            case NavParsers.TBT_DESTINATION: return M_FINISH;
            default: return 0;
        }
    }

    /** Озвучивать ли манёвр. kmh <0 — скорость неизвестна. Любой поворот на скорости выше fastKmh (кроме «прямо» и финиша) тоже озвучивается. */
    static boolean allowed(int tbt, float kmh, boolean sel, int mask, boolean fast, int fastKmh) {
        int c = categoryOf(tbt);
        if (c == 0) return false;
        if (!sel) return true;
        if ((mask & c) != 0) return true;
        return fast && kmh > fastKmh && c != M_AHEAD && c != M_FINISH;
    }
    /** Стиль предупреждения о превышении: WORD — «Внимание. Снизьте скорость. Лимит N км/ч»; CHIME — сигнал «дзынь» + «N километров в час»;
     *  CHIME_ONLY — только сигнал; SHORT — только «N километров в час». Сигнал есть только у голоса Leah, для других движков действует WORD. */
    public static volatile String alertStyle = "WORD";
    /** Движок, на котором поднят TTS: встроенный Leah (если файл Karta читается) или системный по умолчанию. */
    public static volatile String engineName = "—";
    private boolean usingLeah = false;
    private static volatile boolean usingLeahNow = false;
    private long lastLeahCheck = 0;
    private Context appCtx;

    private AudioManager am;
    private AudioFocusRequest focusReq;
    private TextToSpeech tts;
    private volatile boolean ready = false;
    private int    curTbt = 0, pendTbt = 0, lastBucket = 99, lastDist = -1;
    private long   pendSince = 0, lastSpokeMs = 0;
    /** Последний результат озвучки для экрана статуса (чтобы было видно, дошло ли дело до динамика). */
    public static volatile String lastResult = "ещё не озвучивали";
    private static volatile TtsAnnouncer instance;
    private volatile long lastSpeakAt = 0;
    private volatile boolean started = false;
    private static final long TBT_STABLE_MS = 1500, MIN_GAP_MS = 5000;
    private final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
    /** Страховка: если движок не прислал onDone/onError, фокус всё равно отпускаем. */
    private final Runnable focusTimeout = new Runnable() { @Override public void run() { Dbg.log(TAG, "focus timeout"); abandonFocus(); } };
    private static final long FOCUS_MAX_MS = 12000;

    public void init(final Context ctx) {
        if (tts != null) return;
        appCtx = ctx.getApplicationContext(); initChannel = channel; instance = this;
        try { am = (AudioManager) ctx.getApplicationContext().getSystemService(Context.AUDIO_SERVICE); } catch (Throwable ignore) {}
        try {
            usingLeah = LeahProbe.fileReadable();
            usingLeahNow = usingLeah;
            lastLeahCheck = System.currentTimeMillis();
            TextToSpeech.OnInitListener il = new TextToSpeech.OnInitListener() {
                @Override public void onInit(int st) {
                    if (st != TextToSpeech.SUCCESS) {
                        available = false; status = "нет TTS-движка (код " + st + ")";
                        Log.w(TAG, "init fail " + st);
                        return;
                    }
                    available = true;
                    int r = TextToSpeech.LANG_NOT_SUPPORTED;
                    try { r = tts.setLanguage(new Locale("ru", "RU")); } catch (Throwable ignore) {}
                    Dbg.log(TAG, "setLanguage(ru) -> " + r + " engine=" + tts.getDefaultEngine());
                    ruOk = (r == TextToSpeech.LANG_AVAILABLE || r == TextToSpeech.LANG_COUNTRY_AVAILABLE
                            || r == TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE);
                    int engines = 0;
                    try { List<TextToSpeech.EngineInfo> es = tts.getEngines(); engines = es == null ? 0 : es.size(); }
                    catch (Throwable ignore) {}
                    engineName = usingLeah ? "Leah (встроенный)" : String.valueOf(tts.getDefaultEngine());
                    status = "движок " + engineName + ", всего " + engines + ", рус голос: " + (ruOk ? "да" : "нет");
                    try {
                        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                            @Override public void onStart(String id) { started = true; lastResult = "играет (onStart)"; Dbg.log(TAG, "onStart " + id); }
                            @Override public void onDone(String id) { lastResult = "озвучено (onDone)"; Dbg.log(TAG, "onDone " + id); abandonFocus(); }
                            @Override public void onError(String id) { lastResult = "ошибка движка"; Dbg.log(TAG, "onError " + id); abandonFocus(); }
                            @Override public void onError(String id, int code) { lastResult = "ошибка движка, код " + code; Dbg.log(TAG, "onError " + id + " code=" + code); abandonFocus(); }
                            @Override public void onStop(String id, boolean interrupted) { Dbg.log(TAG, "onStop " + id); abandonFocus(); }
                        });
                    } catch (Throwable ignore) {}
                    ready = true;
                    Log.i(TAG, status);
                }
            };
            tts = usingLeah ? new TextToSpeech(ctx.getApplicationContext(), il, LeahProbe.ENGINE_PACKAGE)
                            : new TextToSpeech(ctx.getApplicationContext(), il);
        } catch (Throwable t) {
            available = false; status = "ошибка init: " + t;
            Log.w(TAG, "init", t);
        }
    }

    /** Озвучить манёвр, если изменились тип или зона дистанции. Безопасно звать каждый тик. */
    public void announce(int tbt, int distMeters) {
        if (tts != null && !channel.equals(initChannel) && appCtx != null) {   // смена канала: GIS11 требует движок без AudioAttributes
            ready = false; shutdown(); init(appCtx); return;
        }
        long nowCk = System.currentTimeMillis();
        if (tts != null && appCtx != null && nowCk - lastLeahCheck > 15000) {   // файл Karta стал читаемым (право выдали) или пропал: переподнимаем движок
            lastLeahCheck = nowCk;
            if (LeahProbe.fileReadable() != usingLeah) { ready = false; shutdown(); init(appCtx); return; }
        }
        if (!ready || tts == null) return;
        if (!allowed(tbt, BridgeService.currentKmh(), selOnly, maneuverMask, fastOn, fastKmh)) return;
        String phrase = NavParsers.tbtToPhraseRu(tbt);
        if (phrase.isEmpty() && tbt != NavParsers.TBT_DESTINATION) return;

        long now = System.currentTimeMillis();
        int bucket = distBucket(distMeters, leadM);
        if (bucket == SILENT) return;   // ещё дальше, чем «за сколько говорить»
        // смена типа манёвра считается новым манёвром, только если держится дольше TBT_STABLE_MS (CV/уведомление мигают стрелкой)
        if (tbt != curTbt) {
            if (pendTbt != tbt) { pendTbt = tbt; pendSince = now; return; }
            if (now - pendSince < TBT_STABLE_MS) return;
            curTbt = tbt; lastBucket = 99; lastDist = -1;
        }
        // рост дистанции заметно больше прежней: следующий манёвр того же типа
        if (distMeters >= 0 && lastDist >= 0 && distMeters > lastDist + 60) lastBucket = 99;
        if (distMeters >= 0) lastDist = distMeters;
        if (bucket >= lastBucket) return;              // говорим только когда стало ближе, чем в прошлый раз
        if (now - lastSpokeMs < MIN_GAP_MS) return;    // не чаще одной фразы в 5 с
        lastBucket = bucket; lastSpokeMs = now;

        String say;
        if (tbt == NavParsers.TBT_DESTINATION) {
            say = "Вы прибыли";
        } else if (distMeters >= 0) {
            say = "Через " + distWordsRu(distMeters) + " " + phrase;
        } else {
            say = phrase;
        }
        try {
            Bundle params = buildParams();
            AudioAttributes aa = attrs();
            if (!"GIS11".equals(channel)) tts.setAudioAttributes(aa);
            requestFocus(aa);   // фокус берём только на время фразы
            started = false; lastSpeakAt = now; lastResult = "отправлено движку: " + say;
            int r = tts.speak(say, TextToSpeech.QUEUE_FLUSH, params, "nav-" + now);
            h.postDelayed(new Runnable() { public void run() {
                if (!started && System.currentTimeMillis() - lastSpeakAt >= 3000 && lastResult.startsWith("отправлено")) {
                    lastResult = "движок не начал играть за 3 с (нет голоса/данных?)"; Dbg.log(TAG, lastResult);
                } } }, 3200);
            Dbg.log(TAG, "volume_gis_speaker=" + android.provider.Settings.System.getString(appCtx.getContentResolver(), "volume_gis_speaker"));
            Dbg.log(TAG, "speak '" + say + "' ch=" + channel + " ru=" + ruOk + " -> " + (r == TextToSpeech.SUCCESS ? "OK" : "ERR " + r));
            if (r != TextToSpeech.SUCCESS) abandonFocus();
        } catch (Throwable t) { Log.w(TAG, "speak", t); Dbg.log(TAG, "speak exc " + t); abandonFocus(); }
    }

    /** Сбросить память о манёвре (HUD погашен): следующий манёвр озвучится заново. */
    public void reset() { curTbt = 0; pendTbt = 0; lastBucket = 99; lastDist = -1; }

    /** Кнопка «Озвучить пример»: говорит сразу, независимо от тумблера и манёвров. Возвращает текст для тоста. */
    public static String speakTest() {
        final TtsAnnouncer t = instance;
        if (t == null || !t.ready || t.tts == null) return "Движок озвучки не готов: " + status;
        try {
            Bundle params = buildParams();
            AudioAttributes aa = attrs();
            if (!"GIS11".equals(channel)) t.tts.setAudioAttributes(aa);
            t.requestFocus(aa);
            t.started = false; t.lastSpeakAt = System.currentTimeMillis(); lastResult = "тест: отправлено движку";
            int r = t.tts.speak("Через двести метров поверните направо", TextToSpeech.QUEUE_FLUSH, params, "test-" + t.lastSpeakAt);
            Dbg.log(TAG, "TEST speak ch=" + channel + " ru=" + ruOk + " -> " + r);
            if (r != TextToSpeech.SUCCESS) { t.abandonFocus(); return "Движок отказал, код " + r; }
            t.h.postDelayed(new Runnable() { public void run() {
                if (!t.started && lastResult.startsWith("тест")) lastResult = "тест: движок не начал играть за 3 с";
            } }, 3200);
            return "Озвучка запущена (канал " + channel + ")";
        } catch (Throwable e) { Dbg.log(TAG, "TEST exc " + e); return "Ошибка: " + e; }
    }

    /** Параметры озвучки: поток 11 (запасной канал) и мягкая громкость (KEY_PARAM_VOLUME, 0..1) поверх громкости канала. */
    private static Bundle buildParams() {
        Bundle b = new Bundle();
        if ("GIS11".equals(channel)) b.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, 11);   // STREAM_GIS
        if (volume < 100) {
            // Leah ослабляет звук сама (программно, по децибелам): штатная громкость трека на аудиотракте ГУ не действовала.
            // Для остальных движков остаётся штатный параметр, чтобы не ослаблять дважды.
            if (usingLeahNow) b.putFloat(AudioGain.KEY_GAIN, volume / 100f);
            else b.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume / 100f);
        }
        return b.isEmpty() ? null : b;
    }

    private static AudioAttributes attrs() {
        AudioAttributes.Builder b = new AudioAttributes.Builder().setContentType(AudioAttributes.CONTENT_TYPE_SPEECH);
        if ("GIS".equals(channel)) {
            b.setUsage(17);
            AudioAttributes a = b.build();
            if (a.getUsage() != 17) {   // Builder не принял кастомный usage: ставим поля напрямую
                try { java.lang.reflect.Field f = AudioAttributes.class.getDeclaredField("mUsage"); f.setAccessible(true); f.setInt(a, 17); }
                catch (Throwable t) { Log.w(TAG, "usage17", t); }
            }
            try { java.lang.reflect.Field f = AudioAttributes.class.getDeclaredField("mContentType"); f.setAccessible(true); f.setInt(a, 5); }
            catch (Throwable ignore) {}
            return a;
        }
        b.setUsage(AudioAttributes.USAGE_MEDIA);
        return b.build();
    }

    /** Как у штатной карты: просим кратковременный фокус с приглушением остальных. */
    private void requestFocus(AudioAttributes aa) {
        if (am == null) return;
        abandonFocus();
        try {
            focusReq = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(aa).setWillPauseWhenDucked(false).build();
            int fr = am.requestAudioFocus(focusReq);
            Dbg.log(TAG, "focus request -> " + fr);
            h.removeCallbacks(focusTimeout); h.postDelayed(focusTimeout, FOCUS_MAX_MS);
        } catch (Throwable t) { Log.w(TAG, "focus", t); focusReq = null; }
    }

    private void abandonFocus() {
        h.removeCallbacks(focusTimeout);
        AudioFocusRequest r = focusReq; focusReq = null;
        if (r == null || am == null) return;
        try { am.abandonAudioFocusRequest(r); } catch (Throwable ignore) {}
    }

    // ---------------------------------------------------------------- лимит скорости и превышение
    private int limStable = 0, limCand = 0, limSpoken = 0;
    private long limCandSince = 0, lastOverMs = 0, absentSince = 0;

    /**
     * Озвучка лимита (при смене знака, он должен продержаться 1,5 с) и превышения (скорость > лимит + допуск, не чаще gapS).
     * lim = 0 — знака нет; kmh < 0 — скорости нет. Манёвр не прерываем: фразы лимита идут в очередь и пропускаются, если манёвр говорили <3 с назад.
     */
    /** Окно зоны камеры, м: за сколько до камеры следим за превышением. Зависит от лимита, при лимите 80+ и скорости выше 80 берём hiWindow;
     *  не меньше пути за 5 с на текущей скорости. */
    /** Тонкие настройки окон зоны камеры (расширенные): лимит до 30 / 40–50 / 60–70, м; запас по времени, с. */
    public static volatile int camW30 = 120, camW50 = 200, camW70 = 300, camReachS = 5;

    static int camWindow(int lim, float kmh, int hiWindow) {
        int base = (lim >= 80 && kmh > 80) ? hiWindow : lim >= 60 ? camW70 : lim >= 40 ? camW50 : camW30;
        int reach = kmh > 0 ? (int) (kmh / 3.6f * camReachS) : 0;
        return Math.max(base, reach);
    }

    public void announceLimit(int lim, float kmh, boolean limOn, boolean overOn, int margin, int gapS,
                              boolean camOnly, int camDist, int camHiWindow) {
        if (!ready || tts == null) return;
        long now = System.currentTimeMillis();
        if (lim <= 0) { limCand = 0; if (absentSince == 0) absentSince = now; if (limSpoken != 0 && now - absentSince > 20000) limSpoken = 0; return; }
        absentSince = 0;
        if (lim != limCand) { limCand = lim; limCandSince = now; return; }
        if (now - limCandSince < 1500) return;
        if (now - lastSpokeMs < 3000) return;
        boolean newLim = lim != limSpoken;
        boolean inZone = !camOnly || (camDist >= 0 && camDist <= camWindow(lim, kmh, camHiWindow));
        if (overOn && inZone && kmh >= 0 && kmh > lim + margin && now - lastOverMs >= gapS * 1000L && speakable(lim)) {
            lastOverMs = now; limSpoken = lim; lastSpokeMs = now;
            say(overText(lim), "over-", false);
        } else if (limOn && newLim && speakable(lim)) {
            limSpoken = lim; lastSpokeMs = now;
            say("Лимит " + lim + " км/ч", "lim-", false);
        } else if (newLim && !speakable(lim)) {
            limSpoken = lim;   // голос Leah не знает такого числа: молчим, а не называем чужое
        }
    }

    /** Текст предупреждения о превышении по выбранному стилю. Токен «@имя» — фраза Leah напрямую (сигнал). */
    String overText(int lim) {
        String st = usingLeah ? alertStyle : "WORD";
        if ("CHIME".equals(st)) return "@approaching_controlled_speed_zone " + lim + " км/ч";
        if ("CHIME_ONLY".equals(st)) return "@approaching_controlled_speed_zone";
        if ("SHORT".equals(st)) return lim + " км/ч";
        return "Внимание. Снизьте скорость. Лимит " + lim + " км/ч";
    }

    /** Leah произносит только скорости 30–130 с шагом 10; другие движки — любые. */
    private boolean speakable(int lim) { return !usingLeah || (lim >= 30 && lim <= 130 && lim % 10 == 0); }

    private void say(String text, String idPrefix, boolean flush) {
        try {
            Bundle params = buildParams();
            AudioAttributes aa = attrs();
            if (!"GIS11".equals(channel)) tts.setAudioAttributes(aa);
            requestFocus(aa);
            started = false; lastSpeakAt = System.currentTimeMillis(); lastResult = "отправлено движку: " + text;
            int r = tts.speak(text, flush ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD, params, idPrefix + lastSpeakAt);
            Dbg.log(TAG, "speak '" + text + "' ch=" + channel + " -> " + (r == TextToSpeech.SUCCESS ? "OK" : "ERR " + r));
            if (r != TextToSpeech.SUCCESS) abandonFocus();
        } catch (Throwable t) { Log.w(TAG, "say", t); Dbg.log(TAG, "say exc " + t); abandonFocus(); }
    }

    public void shutdown() {
        ready = false; curTbt = 0; pendTbt = 0; lastBucket = 99; lastDist = -1; limCand = 0; limSpoken = 0;
        abandonFocus();
        if (tts != null) { try { tts.stop(); tts.shutdown(); } catch (Throwable ignore) {} tts = null; }
    }

    static final int SILENT = 4;

    /** Зона дистанции: SILENT — дальше lead (молчим); 1 — единственная фраза на манёвр (повторов нет). −1 — дистанции нет. */
    static int distBucket(int m, int lead) {
        if (m < 0) return -1;
        if (m > lead) return SILENT;
        return 1;
    }

    private static String distWordsRu(int m) {
        if (m >= 1000) {
            double km = m / 1000.0;
            return String.format(Locale.US, "%.1f", km).replace('.', ',') + " километра";
        }
        // округлим до «читаемого» шага
        int r = m >= 100 ? (m / 50) * 50 : (m / 10) * 10;
        if (r <= 0) r = m;
        return r + " метров";
    }
}
