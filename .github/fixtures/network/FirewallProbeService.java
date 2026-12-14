package com.aistra.hail.testfixture.network;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.nio.ByteBuffer;

/** Host traffic crosses the UID firewall; a local loopback probe could bypass it. */
public final class FirewallProbeService extends Service {
    private volatile boolean running;
    private Thread worker;
    private Thread udpWorker;
    private Thread persistentWorker;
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
        udpWorker = new Thread(() -> {
            long acknowledgements = ProbeState.read(this, "firewall-udp-acks.txt");
            while (running) {
                try (DatagramSocket socket = new DatagramSocket()) {
                    socket.setSoTimeout(500);
                    socket.connect(new InetSocketAddress("10.0.2.2", 18765));
                    byte[] request = ByteBuffer.allocate(8).putLong(acknowledgements + 1).array();
                    socket.send(new DatagramPacket(request, request.length));
                    byte[] response = new byte[8];
                    DatagramPacket packet = new DatagramPacket(response, response.length);
                    socket.receive(packet);
                    if (packet.getLength() == 8 && ByteBuffer.wrap(response).getLong() ==
                            ((acknowledgements + 1) ^ 0x5a8cf130263bL)) {
                        ProbeState.write(this, "firewall-udp-acks.txt", ++acknowledgements);
                    }
                } catch (IOException expectedWhileBlocked) { }
                if (!pause()) break;
            }
        }, "hail-firewall-udp-probe");
        persistentWorker = new Thread(() -> {
            long acknowledgements = ProbeState.read(this, "firewall-existing-tcp-acks.txt");
            long connections = ProbeState.read(this, "firewall-existing-tcp-connections.txt");
            while (running) {
                try (Socket socket = new Socket()) {
                    socket.connect(new InetSocketAddress("10.0.2.2", 18765), 500);
                    socket.setSoTimeout(500);
                    ProbeState.write(this, "firewall-existing-tcp-connections.txt", ++connections);
                    DataOutputStream output = new DataOutputStream(socket.getOutputStream());
                    DataInputStream input = new DataInputStream(socket.getInputStream());
                    while (running) {
                        output.writeLong(acknowledgements + 1);
                        output.flush();
                        if (input.readLong() == ((acknowledgements + 1) ^ 0x5a8cf130263bL))
                            ProbeState.write(this, "firewall-existing-tcp-acks.txt", ++acknowledgements);
                        if (!pause()) break;
                    }
                } catch (IOException expectedWhileBlocked) { }
                if (!pause()) break;
            }
        }, "hail-firewall-existing-tcp-probe");
        udpWorker.start();
        persistentWorker.start();
    }
    private boolean pause() {
        try { Thread.sleep(125); return running; }
        catch (InterruptedException stopped) { Thread.currentThread().interrupt(); return false; }
    }
    @Override public int onStartCommand(Intent intent, int flags, int startId) { return START_STICKY; }
    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public void onDestroy() {
        running = false;
        if (worker != null) worker.interrupt();
        if (udpWorker != null) udpWorker.interrupt();
        if (persistentWorker != null) persistentWorker.interrupt();
        super.onDestroy();
    }
}
