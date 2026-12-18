package com.gs8.navtbox;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;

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
    private Context appCtx;

    private AudioManager am;
    private AudioFocusRequest focusReq;
    private TextToSpeech tts;
    private volatile boolean ready = false;
    private String lastKey = "";
    private long   lastSpokeMs = 0;
    private final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
    /** Страховка: если движок не прислал onDone/onError, фокус всё равно отпускаем. */
    private final Runnable focusTimeout = new Runnable() { @Override public void run() { Dbg.log(TAG, "focus timeout"); abandonFocus(); } };
    private static final long FOCUS_MAX_MS = 12000;

    public void init(final Context ctx) {
        if (tts != null) return;
        appCtx = ctx.getApplicationContext(); initChannel = channel;
        try { am = (AudioManager) ctx.getApplicationContext().getSystemService(Context.AUDIO_SERVICE); } catch (Throwable ignore) {}
        try {
            tts = new TextToSpeech(ctx.getApplicationContext(), new TextToSpeech.OnInitListener() {
                @Override public void onInit(int st) {
                    if (st != TextToSpeech.SUCCESS) {
                        available = false; status = "нет TTS-движка (код " + st + ")";
                        Log.w(TAG, "init fail " + st);
                        return;
                    }
                    available = true;
                    int r = TextToSpeech.LANG_NOT_SUPPORTED;
                    try { r = tts.setLanguage(new Locale("ru", "RU")); } catch (Throwable ignore) {}
                    ruOk = (r == TextToSpeech.LANG_AVAILABLE || r == TextToSpeech.LANG_COUNTRY_AVAILABLE
                            || r == TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE);
                    int engines = 0;
                    try { List<TextToSpeech.EngineInfo> es = tts.getEngines(); engines = es == null ? 0 : es.size(); }
                    catch (Throwable ignore) {}
                    status = "движков " + engines + ", рус голос: " + (ruOk ? "да" : "нет");
                    try {
                        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                            @Override public void onStart(String id) { Dbg.log(TAG, "onStart " + id); }
                            @Override public void onDone(String id) { Dbg.log(TAG, "onDone " + id); abandonFocus(); }
                            @Override public void onError(String id) { Dbg.log(TAG, "onError " + id); abandonFocus(); }
                            @Override public void onStop(String id, boolean interrupted) { Dbg.log(TAG, "onStop " + id); abandonFocus(); }
                        });
                    } catch (Throwable ignore) {}
                    ready = true;
                    Log.i(TAG, status);
                }
            });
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
        if (!ready || tts == null) return;
        String phrase = NavParsers.tbtToPhraseRu(tbt);
        if (phrase.isEmpty() && tbt != NavParsers.TBT_DESTINATION) return;

        String key = tbt + "@" + distBucket(distMeters);
        long now = System.currentTimeMillis();
        if (key.equals(lastKey)) return;  // один раз на (тип манёвра, зона дистанции), без повторов
        lastKey = key; lastSpokeMs = now;

        String say;
        if (tbt == NavParsers.TBT_DESTINATION) {
            say = "Вы прибыли";
        } else if (distMeters >= 0) {
            say = "Через " + distWordsRu(distMeters) + " " + phrase;
        } else {
            say = phrase;
        }
        try {
            Bundle params = null;
            AudioAttributes aa = attrs();
            if ("GIS11".equals(channel)) {
                params = new Bundle();
                params.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, 11);   // STREAM_GIS
            } else {
                tts.setAudioAttributes(aa);
            }
            requestFocus(aa);   // фокус берём только на время фразы
            int r = tts.speak(say, TextToSpeech.QUEUE_FLUSH, params, "nav-" + now);
            Dbg.log(TAG, "speak '" + say + "' ch=" + channel + " ru=" + ruOk + " -> " + (r == TextToSpeech.SUCCESS ? "OK" : "ERR " + r));
            if (r != TextToSpeech.SUCCESS) abandonFocus();
        } catch (Throwable t) { Log.w(TAG, "speak", t); Dbg.log(TAG, "speak exc " + t); abandonFocus(); }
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

    public void shutdown() {
        ready = false; lastKey = "";
        abandonFocus();
        if (tts != null) { try { tts.stop(); tts.shutdown(); } catch (Throwable ignore) {} tts = null; }
    }

    private static int distBucket(int m) {
        if (m < 0) return -1;
        if (m > 500) return 3;
        if (m > 200) return 2;
        if (m > 80)  return 1;
        return 0;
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
