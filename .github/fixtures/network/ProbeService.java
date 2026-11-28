package com.aistra.hail.testfixture.network;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.util.Log;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;

/** Runs in :worker and records only messages acknowledged over a real TCP socket. */
public final class ProbeService extends Service {
    private static final long ACK_MASK = 0x5a8cf130263bL;
    private volatile boolean running;
    private volatile ServerSocket listener;
    private volatile Socket client;
    private Thread traffic;

    @Override public void onCreate() {
        super.onCreate();
        running = true;
        traffic = new Thread(this::exchangePackets, "hail-fixture-traffic");
        traffic.start();
    }

    private void exchangePackets() {
        try {
            // Explicit loopback bytes avoid DNS or any connection outside the emulator.
            InetAddress loopback = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
            listener = new ServerSocket(0, 1, loopback);
            listener.setSoTimeout(5000);
            Thread echo = new Thread(this::echoPackets, "hail-fixture-echo");
            echo.start();
            client = new Socket(loopback, listener.getLocalPort());
            client.setSoTimeout(3000);
            client.setTcpNoDelay(true);
            DataInputStream input = new DataInputStream(client.getInputStream());
            DataOutputStream output = new DataOutputStream(client.getOutputStream());
            long confirmed = ProbeState.read(this, "network-acks.txt");
            while (running) {
                long sequence = confirmed + 1;
                output.writeLong(sequence);
                output.flush();
                if (input.readLong() != (sequence ^ ACK_MASK)) {
                    throw new IOException("Unexpected TCP acknowledgement");
                }
                ProbeState.write(this, "network-acks.txt", ++confirmed);
                Thread.sleep(125);
            }
        } catch (IOException | InterruptedException failure) {
            if (running) Log.e("HailNetworkFixture", "TCP traffic stopped unexpectedly", failure);
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
        } finally {
            close(client);
            close(listener);
        }
    }

    private void echoPackets() {
        try (Socket peer = listener.accept()) {
            peer.setSoTimeout(3000);
            peer.setTcpNoDelay(true);
            DataInputStream input = new DataInputStream(peer.getInputStream());
            DataOutputStream output = new DataOutputStream(peer.getOutputStream());
            while (running) {
                output.writeLong(input.readLong() ^ ACK_MASK);
                output.flush();
            }
        } catch (IOException failure) {
            if (running) Log.e("HailNetworkFixture", "TCP echo stopped unexpectedly", failure);
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // A sticky service must still remain stopped when Hail disables its package.
        return START_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        running = false;
        close(client);
        close(listener);
        traffic.interrupt();
        super.onDestroy();
    }

    private static void close(Closeable stream) {
        if (stream != null) try { stream.close(); } catch (IOException ignored) { }
    }
}
