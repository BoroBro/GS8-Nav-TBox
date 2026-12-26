package com.gs8.navtbox.leahtts;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;

import java.util.ArrayList;

public class CheckVoiceData extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ArrayList<String> avail = new ArrayList<>();
        avail.add("rus-RUS");
        Intent r = new Intent();
        r.putStringArrayListExtra(TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES, avail);
        r.putStringArrayListExtra(TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES, new ArrayList<String>());
        setResult(TextToSpeech.Engine.CHECK_VOICE_DATA_PASS, r);
        finish();
    }
}
