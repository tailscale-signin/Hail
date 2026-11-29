package com.aistra.hail.testfixture.network;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;

/** Host traffic crosses the UID firewall; a local loopback probe could bypass it. */
public final class FirewallProbeService extends Service {
    private volatile boolean running;
    private Thread worker;
    @Override public void onCreate() {
        super.onCreate();
        running = true;
        worker = new Thread(() -> {
            long acknowledgements = ProbeState.read(this, "firewall-acks.txt");
            long heartbeat = ProbeState.read(this, "firewall-heartbeat.txt");
            while (running) {
                try {
                    ProbeState.write(this, "firewall-heartbeat.txt", ++heartbeat);
                    try (Socket socket = new Socket()) {
                        socket.connect(new InetSocketAddress("10.0.2.2", 18765), 500);
                        socket.setSoTimeout(500);
                        DataOutputStream output = new DataOutputStream(socket.getOutputStream());
                        output.writeLong(acknowledgements + 1);
                        output.flush();
                        long received = new DataInputStream(socket.getInputStream()).readLong();
                        if (received == ((acknowledgements + 1) ^ 0x5a8cf130263bL)) {
                            ProbeState.write(this, "firewall-acks.txt", ++acknowledgements);
                        }
                    }
                } catch (IOException expectedWhileBlocked) {
                    // Continue executing and retry: policy must stop packets, not the worker.
                }
                try { Thread.sleep(125); }
                catch (InterruptedException stopped) { Thread.currentThread().interrupt(); break; }
            }
        }, "hail-firewall-probe");
        worker.start();
    }
    @Override public int onStartCommand(Intent intent, int flags, int startId) { return START_STICKY; }
    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public void onDestroy() {
        running = false;
        if (worker != null) worker.interrupt();
        super.onDestroy();
    }
}
