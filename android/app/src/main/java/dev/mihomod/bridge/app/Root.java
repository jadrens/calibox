package dev.mihomod.bridge.app;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import dev.mihomod.bridge.Lang;
import dev.mihomod.bridge.R;

/** Runs shell scripts through su. Magisk and KernelSU show their grant prompt on first use. */
final class Root {
    static final class Result {
        final int code;
        final String output;

        Result(int code, String output) {
            this.code = code;
            this.output = output;
        }

        boolean ok() { return code == 0; }
    }

    private Root() {}

    static boolean available() {
        try {
            Result result = run("id -u", 15);
            return result.ok() && result.output.trim().equals("0");
        } catch (IOException e) {
            return false;
        }
    }

    /** Runs the script with stderr merged into stdout; a timeout kills su and fails. */
    static Result run(String script, int timeoutSeconds) throws IOException {
        Process process;
        try {
            process = new ProcessBuilder("su").redirectErrorStream(true).start();
        } catch (IOException e) {
            throw new IOException(Lang.text(R.string.err_no_su), e);
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            try (InputStream input = process.getInputStream()) {
                byte[] buffer = new byte[4096];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    synchronized (output) {
                        if (output.size() < 1024 * 1024) output.write(buffer, 0, count);
                    }
                }
            } catch (IOException ignored) {
            }
        }, "su-output");
        reader.start();
        try (OutputStream input = process.getOutputStream()) {
            input.write(script.getBytes(StandardCharsets.UTF_8));
            input.write("\nexit $?\n".getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            // su may refuse and exit before reading the script; the exit code reports it.
        }
        try {
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IOException(Lang.text(R.string.err_root_timeout));
            }
            reader.join(2000);
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException(Lang.text(R.string.err_root_interrupted), e);
        }
        synchronized (output) {
            return new Result(process.exitValue(),
                    new String(output.toByteArray(), StandardCharsets.UTF_8));
        }
    }

    /** Single-quotes a value for /system/bin/sh. */
    static String quote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }
}
