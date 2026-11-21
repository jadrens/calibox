package dev.mihomod.bridge.app;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Subscription download with user headers, an optional proxy and byte progress. Plain Java, so
 * the parsing is covered by the host regression tests.
 */
final class ProfileDownload {
    static final String PROXY_DIRECT = "direct";
    static final String PROXY_CORE = "core";
    static final String PROXY_CUSTOM = "custom";

    static final String DEFAULT_USER_AGENT = "clash.meta";

    interface Progress {
        /** Bytes read so far and the advertised length, or -1 when the server sent none. */
        void update(long read, long total);

        /** The body has been read completely. */
        void finished(long read);
    }

    private ProfileDownload() {}

    /**
     * One "Name: value" per line; blank lines and lines starting with # are skipped. Later lines
     * replace earlier ones with the same name, case-insensitively, as HTTP treats them.
     */
    static Map<String, String> parseHeaders(String text) {
        Map<String, String> headers = new LinkedHashMap<>();
        Map<String, String> names = new LinkedHashMap<>();
        if (text == null) return headers;
        int number = 0;
        for (String raw : text.split("\n", -1)) {
            number++;
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int colon = line.indexOf(':');
            if (colon <= 0) throw new IllegalArgumentException("line " + number + ": expected Name: value");
            String name = line.substring(0, colon).trim();
            String value = line.substring(colon + 1).trim();
            if (!isToken(name)) throw new IllegalArgumentException("line " + number + ": invalid header name");
            for (int i = 0; i < value.length(); i++) {
                char ch = value.charAt(i);
                if (ch < 0x20 && ch != '\t' || ch == 0x7f)
                    throw new IllegalArgumentException("line " + number + ": invalid character in value");
            }
            String previous = names.put(name.toLowerCase(Locale.ROOT), name);
            if (previous != null) headers.remove(previous);
            headers.put(name, value);
        }
        return headers;
    }

    private static boolean isToken(String name) {
        if (name.isEmpty()) return false;
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            boolean ok = ch >= 'a' && ch <= 'z' || ch >= 'A' && ch <= 'Z' || ch >= '0' && ch <= '9'
                    || "!#$%&'*+-.^_`|~".indexOf(ch) >= 0;
            if (!ok) return false;
        }
        return true;
    }

    /**
     * {@code http://host:port}, {@code socks5://host:port} or a bare {@code host:port} (HTTP).
     * IPv6 hosts go in brackets. An empty string means no proxy.
     */
    static Proxy parseProxy(String spec) {
        String value = spec == null ? "" : spec.trim();
        if (value.isEmpty()) return Proxy.NO_PROXY;
        Proxy.Type type = Proxy.Type.HTTP;
        int scheme = value.indexOf("://");
        if (scheme >= 0) {
            String name = value.substring(0, scheme).toLowerCase(Locale.ROOT);
            if (name.equals("socks5") || name.equals("socks") || name.equals("socks5h")) type = Proxy.Type.SOCKS;
            else if (!name.equals("http")) throw new IllegalArgumentException("unsupported proxy scheme " + name);
            value = value.substring(scheme + 3);
        }
        if (value.endsWith("/")) value = value.substring(0, value.length() - 1);
        int colon = value.lastIndexOf(':');
        if (colon <= 0 || colon == value.length() - 1) throw new IllegalArgumentException("expected host:port");
        String host = value.substring(0, colon);
        if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
        if (host.isEmpty() || host.indexOf('/') >= 0 || host.indexOf('@') >= 0)
            throw new IllegalArgumentException("expected host:port");
        int port;
        try {
            port = Integer.parseInt(value.substring(colon + 1));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("invalid port");
        }
        if (port < 1 || port > 65535) throw new IllegalArgumentException("invalid port");
        return new Proxy(type, InetSocketAddress.createUnresolved(host, port));
    }

    /** The local listener of a running core, preferring mixed, then HTTP, then SOCKS. */
    static Proxy coreProxy(int mixedPort, int httpPort, int socksPort) {
        if (mixedPort > 0) return new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", mixedPort));
        if (httpPort > 0) return new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", httpPort));
        if (socksPort > 0) return new Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved("127.0.0.1", socksPort));
        return null;
    }

    /** Opens the subscription; the returned stream reports progress while it is read. */
    static InputStream open(String address, Map<String, String> headers, Proxy proxy,
            Progress progress) throws IOException {
        URL url = new URL(address);
        HttpURLConnection connection = (HttpURLConnection) (proxy == null
                ? url.openConnection() : url.openConnection(proxy));
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(30000);
        connection.setInstanceFollowRedirects(true);
        connection.setRequestProperty("User-Agent", DEFAULT_USER_AGENT);
        for (Map.Entry<String, String> header : headers.entrySet())
            connection.setRequestProperty(header.getKey(), header.getValue());
        int code;
        try {
            code = connection.getResponseCode();
        } catch (IOException e) {
            connection.disconnect();
            throw e;
        }
        if (code != 200) {
            connection.disconnect();
            throw new HttpStatusException(code);
        }
        long total = connection.getContentLengthLong();
        InputStream body = connection.getInputStream();
        if (progress == null) return body;
        progress.update(0, total);
        return new Counting(body, total, progress);
    }

    static final class HttpStatusException extends IOException {
        final int code;

        HttpStatusException(int code) {
            super("HTTP " + code);
            this.code = code;
        }
    }

    /** Reports at most every 100 ms, plus once at the end of the body. */
    static final class Counting extends FilterInputStream {
        private final long total;
        private final Progress progress;
        private long read;
        private long reported;
        private boolean done;

        Counting(InputStream in, long total, Progress progress) {
            super(in);
            this.total = total;
            this.progress = progress;
        }

        @Override public int read() throws IOException {
            int value = super.read();
            count(value < 0 ? -1 : 1);
            return value;
        }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            int count = super.read(buffer, offset, length);
            count(count);
            return count;
        }

        @Override public long skip(long n) throws IOException {
            long skipped = super.skip(n);
            if (skipped > 0) count((int) Math.min(Integer.MAX_VALUE, skipped));
            return skipped;
        }

        private void count(int count) {
            if (done) return;
            if (count < 0) {
                done = true;
                progress.finished(read);
                return;
            }
            read += count;
            long now = System.nanoTime();
            if (now - reported >= 100_000_000L || total > 0 && read >= total) {
                reported = now;
                progress.update(read, total);
            }
        }
    }
}
