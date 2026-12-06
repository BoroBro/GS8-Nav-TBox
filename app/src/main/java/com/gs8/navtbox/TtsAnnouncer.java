package com.gs8.navtbox;

import android.content.Context;
import android.speech.tts.TextToSpeech;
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

    private TextToSpeech tts;
    private volatile boolean ready = false;
    private String lastKey = "";
    private long   lastSpokeMs = 0;

    public void init(final Context ctx) {
        if (tts != null) return;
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
        if (!ready || tts == null) return;
        String phrase = NavParsers.tbtToPhraseRu(tbt);
        if (phrase.isEmpty() && tbt != NavParsers.TBT_DESTINATION) return;

        String key = tbt + "@" + distBucket(distMeters);
        long now = System.currentTimeMillis();
        if (key.equals(lastKey) && (now - lastSpokeMs) < 20000) return;  // не дублируем
        lastKey = key; lastSpokeMs = now;

        String say;
        if (tbt == NavParsers.TBT_DESTINATION) {
            say = "Вы прибыли";
        } else if (distMeters >= 0) {
            say = "Через " + distWordsRu(distMeters) + " " + phrase;
        } else {
            say = phrase;
        }
        try { tts.speak(say, TextToSpeech.QUEUE_FLUSH, null, "nav-" + now); }
        catch (Throwable t) { Log.w(TAG, "speak", t); }
    }

    public void shutdown() {
        ready = false;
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
