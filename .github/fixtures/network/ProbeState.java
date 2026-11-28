package com.aistra.hail.testfixture.network;

import android.content.Context;
import android.util.AtomicFile;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

final class ProbeState {
    private ProbeState() { }

    static long read(Context context, String name) {
        AtomicFile file = new AtomicFile(new File(context.getFilesDir(), name));
        try (BufferedReader input = new BufferedReader(
                new InputStreamReader(file.openRead(), StandardCharsets.UTF_8))) {
            return Long.parseLong(input.readLine());
        } catch (IOException | NumberFormatException ignored) {
            return 0;
        }
    }

    static void write(Context context, String name, long value) throws IOException {
        AtomicFile file = new AtomicFile(new File(context.getFilesDir(), name));
        FileOutputStream output = null;
        try {
            output = file.startWrite();
            output.write((Long.toString(value) + "\n").getBytes(StandardCharsets.UTF_8));
            file.finishWrite(output);
        } catch (IOException failure) {
            file.failWrite(output);
            throw failure;
        }
    }
}
