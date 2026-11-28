package com.aistra.hail.testfixture.network;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.TextView;

/** An explicitly launched, visible activity starts an ordinary background service. */
public final class ProbeActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        TextView text = new TextView(this);
        text.setText("Hail network fixture\nReal TCP loopback acknowledgements are being recorded.");
        text.setPadding(32, 64, 32, 32);
        setContentView(text);
    }

    @Override public void onResume() {
        super.onResume();
        startService(new Intent(this, ProbeService.class));
        sendBroadcast(new Intent(this, ProbeReceiver.class));
    }
}
