package dev.mihomod.bridge;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

final class MihomoApi {
    static final class Response {
        final int code;
        final JSONObject json;

        Response(int code, JSONObject json) {
            this.code = code;
            this.json = json;
        }
    }

    private MihomoApi() {}

    static Response request(int port, String secret, String path, String method, String body) {
        if (port < 1 || port > 65535 || secret.indexOf('\r') >= 0 || secret.indexOf('\n') >= 0)
            return new Response(0, null);
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 1000);
            socket.setSoTimeout(1500);
            byte[] payload = body.getBytes(StandardCharsets.UTF_8);
            String headers = method + " " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\n"
                    + (secret.isEmpty() ? "" : "Authorization: Bearer " + secret + "\r\n")
                    + (payload.length == 0 ? "" : "Content-Type: application/json\r\nContent-Length: "
                            + payload.length + "\r\n")
                    + "Connection: close\r\n\r\n";
            OutputStream output = socket.getOutputStream();
            output.write(headers.getBytes(StandardCharsets.UTF_8));
            output.write(payload);
            output.flush();

            InputStream input = socket.getInputStream();
            ByteArrayOutputStream received = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int headerEnd = -1;
            int code = 0;
            int objectStart = -1;
            int depth = 0;
            boolean quoted = false;
            boolean escaped = false;
            int scanned = 0;
            while (received.size() < 4 * 1024 * 1024) {
                int count = input.read(chunk);
                if (count < 0) break;
                received.write(chunk, 0, count);
                byte[] bytes = received.toByteArray();
                if (headerEnd < 0) {
                    for (int i = 0; i + 3 < bytes.length; i++) {
                        if (bytes[i] == '\r' && bytes[i + 1] == '\n' &&
                                bytes[i + 2] == '\r' && bytes[i + 3] == '\n') {
                            headerEnd = i + 4;
                            break;
                        }
                    }
                    if (headerEnd < 0) continue;
                    String status = new String(bytes, 0, headerEnd, StandardCharsets.US_ASCII);
                    String[] parts = status.split(" ", 3);
                    if (parts.length >= 2) code = Integer.parseInt(parts[1]);
                    if (code == 204 || code >= 400) return new Response(code, null);
                    scanned = headerEnd;
                }
                for (int i = scanned; i < bytes.length; i++) {
                    byte ch = bytes[i];
                    if (objectStart < 0) {
                        if (ch != '{') continue;
                        objectStart = i;
                        depth = 1;
                        continue;
                    }
                    if (escaped) { escaped = false; continue; }
                    if (quoted && ch == '\\') { escaped = true; continue; }
                    if (ch == '"') { quoted = !quoted; continue; }
                    if (!quoted && ch == '{') depth++;
                    if (!quoted && ch == '}' && --depth == 0) {
                        String json = new String(bytes, objectStart, i + 1 - objectStart,
                                StandardCharsets.UTF_8);
                        return new Response(code, new JSONObject(json));
                    }
                }
                scanned = bytes.length;
            }
            return new Response(code, null);
        } catch (Exception ignored) {
            return new Response(0, null);
        }
    }
}
