package com.aistra.hail.testfixture.network;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.TextView;

/** A running app whose network access is controlled independently of freeze. */
public final class FirewallProbeActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        TextView text = new TextView(this);
        text.setText("Hail firewall fixture\nHost TCP, persistent TCP, UDP and worker heartbeat");
        text.setPadding(32, 64, 32, 32);
        setContentView(text);
    }
    @Override public void onResume() {
        super.onResume();
        startService(new Intent(this, FirewallProbeService.class));
    }
}
