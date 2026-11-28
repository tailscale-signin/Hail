package com.aistra.hail.testfixture.network;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;
import java.io.IOException;

public final class ProbeReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        try {
            ProbeState.write(context, "receiver-count.txt",
                    ProbeState.read(context, "receiver-count.txt") + 1);
        } catch (IOException failure) {
            Log.e("HailNetworkFixture", "Cannot record receiver execution", failure);
        }
    }
}
