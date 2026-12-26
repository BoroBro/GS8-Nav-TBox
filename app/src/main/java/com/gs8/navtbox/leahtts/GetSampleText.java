package com.gs8.navtbox.leahtts;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;

public class GetSampleText extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Intent r = new Intent();
        r.putExtra(TextToSpeech.Engine.EXTRA_SAMPLE_TEXT, "Через 300 метров, плавно направо");
        setResult(TextToSpeech.Engine.CHECK_VOICE_DATA_PASS, r);
        finish();
    }
}
