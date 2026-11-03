package dev.mihomod.bridge.app;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

import dev.mihomod.bridge.Lang;
import dev.mihomod.bridge.R;

/**
 * Minimal HTTP/1.1 client for the mihomo external controller. HttpURLConnection cannot send
 * PATCH, which /configs needs, so requests go over a plain socket like the notification bridge.
 */
final class Controller {
    static final class Result {
        final int code;
        final String body;

        Result(int code, String body) {
            this.code = code;
            this.body = body;
        }

        boolean ok() { return code >= 200 && code < 300; }

        JSONObject json() throws IOException {
            try {
                return new JSONObject(body);
            } catch (JSONException e) {
                throw new IOException(Lang.text(R.string.err_not_json, e.getMessage()), e);
            }
        }

        /** mihomo answers failures with {"message": "..."}. */
        String error() {
            try {
                String message = new JSONObject(body).optString("message", "");
                if (!message.isEmpty()) return message;
            } catch (JSONException ignored) {
            }
            return body.isEmpty() ? "HTTP " + code : "HTTP " + code + " " + body.trim();
        }
    }

    interface LineHandler {
        void onLine(String line);
    }

    private static final int BODY_LIMIT = 32 * 1024 * 1024;

    final String host;
    final int port;
    final String secret;

    Controller(String host, int port, String secret) {
        this.host = host;
        this.port = port;
        this.secret = secret == null ? "" : secret;
    }

    String describe() { return host + ":" + port; }

    static String encode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    Result get(String path) throws IOException { return call("GET", path, null, 10000); }

    JSONObject json(String path) throws IOException {
        Result result = get(path);
        if (!result.ok()) throw new IOException(result.error());
        return result.json();
    }

    /** Sends a request and throws with mihomo's own message when it is rejected. */
    Result send(String method, String path, String body) throws IOException {
        Result result = call(method, path, body, 30000);
        if (!result.ok()) throw new IOException(result.error());
        return result;
    }

    Result call(String method, String path, String body, int timeoutMs) throws IOException {
        try (Socket socket = open(timeoutMs)) {
            Response response = request(socket, method, path, body);
            InputStream input = response.body;
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[16384];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (bytes.size() + count > BODY_LIMIT) throw new IOException(Lang.text(R.string.err_response_large));
                bytes.write(buffer, 0, count);
            }
            return new Result(response.code, new String(bytes.toByteArray(), StandardCharsets.UTF_8));
        }
    }

    /**
     * Streams a long-lived endpoint such as /traffic or /logs line by line on the calling thread.
     * Closing the returned handle from another thread ends the stream.
     */
    Closeable stream(String path, int readTimeoutMs, LineHandler handler, Runnable onEnd) {
        final Socket[] holder = new Socket[1];
        final boolean[] closed = new boolean[1];
        Thread thread = new Thread(() -> {
            try (Socket socket = open(readTimeoutMs)) {
                synchronized (holder) {
                    if (closed[0]) return;
                    holder[0] = socket;
                }
                Response response = request(socket, "GET", path, null);
                if (response.code != 200) throw new IOException("HTTP " + response.code);
                InputStream input = response.body;
                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(input, StandardCharsets.UTF_8));
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!line.isEmpty()) handler.onLine(line);
                }
            } catch (IOException ignored) {
            } finally {
                boolean wasClosed;
                synchronized (holder) {
                    wasClosed = closed[0];
                }
                if (!wasClosed && onEnd != null) onEnd.run();
            }
        }, "mihomo-stream" + path);
        thread.setDaemon(true);
        thread.start();
        return () -> {
            Socket socket;
            synchronized (holder) {
                closed[0] = true;
                socket = holder[0];
            }
            if (socket != null) socket.close();
            thread.interrupt();
        };
    }

    private Socket open(int timeoutMs) throws IOException {
        if (secret.indexOf('\r') >= 0 || secret.indexOf('\n') >= 0)
            throw new IOException(Lang.text(R.string.err_secret_newline));
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), 2000);
            socket.setSoTimeout(timeoutMs);
            return socket;
        } catch (IOException e) {
            socket.close();
            throw new IOException(Lang.text(R.string.err_connect, describe()), e);
        }
    }

    private static final class Response {
        final int code;
        final InputStream body;

        Response(int code, InputStream body) {
            this.code = code;
            this.body = body;
        }
    }

    private Response request(Socket socket, String method, String path,
            String body) throws IOException {
        byte[] payload = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
        StringBuilder head = new StringBuilder()
                .append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
                .append("Host: ").append(host).append(':').append(port).append("\r\n")
                .append("Connection: close\r\n");
        if (!secret.isEmpty()) head.append("Authorization: Bearer ").append(secret).append("\r\n");
        if (body != null)
            head.append("Content-Type: application/json\r\nContent-Length: ")
                    .append(payload.length).append("\r\n");
        head.append("\r\n");
        OutputStream output = socket.getOutputStream();
        output.write(head.toString().getBytes(StandardCharsets.UTF_8));
        output.write(payload);
        output.flush();

        InputStream input = new BufferedInputStream(socket.getInputStream());
        String status = readLine(input);
        String[] parts = status.split(" ", 3);
        if (parts.length < 2 || !parts[0].startsWith("HTTP/"))
            throw new IOException(Lang.text(R.string.err_http_response));
        int code;
        try {
            code = Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            throw new IOException(Lang.text(R.string.err_http_status), e);
        }
        long length = -1;
        boolean chunked = false;
        String line;
        while (!(line = readLine(input)).isEmpty()) {
            int colon = line.indexOf(':');
            if (colon < 0) continue;
            String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).trim();
            if (name.equals("content-length")) {
                try {
                    length = Long.parseLong(value);
                } catch (NumberFormatException ignored) {
                }
            } else if (name.equals("transfer-encoding")) {
                chunked = value.toLowerCase(Locale.ROOT).contains("chunked");
            }
        }
        if (code == 204 || code == 304 || method.equals("HEAD"))
            return new Response(code, new ByteArrayInputStream(new byte[0]));
        if (chunked) return new Response(code, new ChunkedInput(input));
        if (length >= 0) return new Response(code, new LimitedInput(input, length));
        return new Response(code, input);
    }

    private static String readLine(InputStream input) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int ch;
        while ((ch = input.read()) != -1) {
            if (ch == '\n') break;
            if (ch != '\r') line.write(ch);
            if (line.size() > 16384) throw new IOException(Lang.text(R.string.err_http_header));
        }
        if (ch == -1 && line.size() == 0) throw new IOException(Lang.text(R.string.err_http_closed));
        return new String(line.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static final class LimitedInput extends FilterInputStream {
        private long remaining;

        LimitedInput(InputStream in, long length) {
            super(in);
            remaining = length;
        }

        @Override public int available() throws IOException {
            return (int) Math.min(remaining, in.available());
        }

        @Override public int read() throws IOException {
            if (remaining <= 0) return -1;
            int value = in.read();
            if (value >= 0) remaining--;
            return value;
        }

        @Override public int read(byte[] buffer, int offset, int count) throws IOException {
            if (remaining <= 0) return -1;
            int value = in.read(buffer, offset, (int) Math.min(count, remaining));
            if (value > 0) remaining -= value;
            return value;
        }
    }

    private static final class ChunkedInput extends FilterInputStream {
        private long remaining;
        private boolean done;

        ChunkedInput(InputStream in) { super(in); }

        private boolean nextChunk() throws IOException {
            if (done) return false;
            if (remaining > 0) return true;
            String size = readLine(in);
            if (size.isEmpty()) size = readLine(in);
            int extension = size.indexOf(';');
            if (extension >= 0) size = size.substring(0, extension);
            try {
                remaining = Long.parseLong(size.trim(), 16);
            } catch (NumberFormatException e) {
                throw new IOException(Lang.text(R.string.err_http_chunk), e);
            }
            if (remaining == 0) {
                done = true;
                return false;
            }
            return true;
        }

        // Only bytes of the current chunk count; the raw stream also holds chunk framing, which
        // would make InputStreamReader block for the next chunk instead of returning a line.
        @Override public int available() throws IOException {
            return done ? 0 : (int) Math.min(remaining, in.available());
        }

        @Override public int read() throws IOException {
            if (!nextChunk()) return -1;
            int value = in.read();
            if (value >= 0) remaining--;
            return value;
        }

        @Override public int read(byte[] buffer, int offset, int count) throws IOException {
            if (!nextChunk()) return -1;
            int value = in.read(buffer, offset, (int) Math.min(count, remaining));
            if (value > 0) remaining -= value;
            return value;
        }
    }
}
