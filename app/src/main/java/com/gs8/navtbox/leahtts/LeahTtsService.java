package com.gs8.navtbox.leahtts;

import android.media.AudioFormat;
import android.speech.tts.SynthesisCallback;
import android.speech.tts.SynthesisRequest;
import android.speech.tts.TextToSpeech;
import android.speech.tts.TextToSpeechService;
import android.util.Log;

import java.util.List;

/** Системный TTS: склеивает записанные фразы Leah из файла Karta по русскому тексту. */
public class LeahTtsService extends TextToSpeechService {
    private static final String TAG = "LeahTts";
    private static final int GAP_MS = 120;     // между фразами
    private static final int PAUSE_MS = 250;   // на запятой
    private static final int TAIL_MS = 400;    // тишина в конце: аудиопуть ГУ может срезать последние доли секунды
    private static final int LEAD_MS = 350;    // тишина в начале: аудиопуть ГУ съедает первые ~0,2 с

    private volatile boolean stop;

    @Override
    protected int onIsLanguageAvailable(String lang, String country, String variant) {
        if ("rus".equals(lang) || "ru".equals(lang)) return TextToSpeech.LANG_COUNTRY_AVAILABLE;
        return TextToSpeech.LANG_NOT_SUPPORTED;
    }

    @Override
    protected String[] onGetLanguage() { return new String[]{"rus", "RUS", ""}; }

    @Override
    protected int onLoadLanguage(String lang, String country, String variant) {
        return onIsLanguageAvailable(lang, country, variant);
    }

    @Override
    protected void onStop() { stop = true; }

    @Override
    protected void onSynthesizeText(SynthesisRequest request, SynthesisCallback callback) {
        stop = false;
        ClipStore store = ClipStore.get();
        String err = store.ensureLoaded();
        if (err != null) {
            Log.e(TAG, err);
            callback.error();
            return;
        }
        float vol = 1f;
        try { if (request.getParams() != null) vol = request.getParams().getFloat(AudioGain.KEY_GAIN, 1f); } catch (Throwable ignore) {}
        final float gain = AudioGain.linear(vol);
        List<String> names = store.composer().compose(request.getCharSequenceText().toString());
        Log.i(TAG, "text=\"" + request.getCharSequenceText() + "\" -> " + names + " gain=" + gain);
        try {
            int rate = 0;
            boolean started = false;
            for (int i = 0; i < names.size() && !stop; i++) {
                String n = names.get(i);
                byte[] data;
                if (PhraseComposer.PAUSE.equals(n)) {
                    if (!started) continue;
                    data = new byte[rate * 2 * PAUSE_MS / 1000];
                } else {
                    ClipDecoder.Pcm p = store.pcm(n);
                    if (!started) {
                        rate = p.sampleRate;
                        callback.start(rate, AudioFormat.ENCODING_PCM_16BIT, 1);
                        started = true;
                        write(callback, new byte[rate * 2 * LEAD_MS / 1000]);
                    }
                    data = AudioGain.apply(p.data, gain);
                }
                write(callback, data);
                if (i + 1 < names.size() && started && !PhraseComposer.PAUSE.equals(n))
                    write(callback, new byte[rate * 2 * GAP_MS / 1000]);
            }
            if (!started) { callback.error(); return; }
            if (!stop) write(callback, new byte[rate * 2 * TAIL_MS / 1000]);
            callback.done();
        } catch (Exception e) {
            Log.e(TAG, "synthesis failed", e);
            callback.error();
        }
    }

    private void write(SynthesisCallback cb, byte[] data) {
        int max = cb.getMaxBufferSize();
        for (int off = 0; off < data.length && !stop; off += max)
            cb.audioAvailable(data, off, Math.min(max, data.length - off));
    }
}
