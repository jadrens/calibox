package dev.mihomod.bridge.app;

import dev.mihomod.bridge.AtomicFiles;
import dev.mihomod.bridge.CoreReadiness;
import java.util.concurrent.TimeoutException;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicReference;

/** Host regressions for file safety, continuous logs, and request ownership. */
public final class RegressionTests {
    public static void main(String[] args) throws Exception {
        atomicWrites();
        profileReplacement();
        continuousLogs();
        latencyResults();
        selectionOrdering();
        readinessTimeout();
        relayNames();
        profileDownloadOptions();
        accentPalettes();
        profileList();
        paging();
        System.out.println("Regression tests passed");
    }

    private static void atomicWrites() throws Exception {
        Path dir = Files.createTempDirectory("mihomod-writes-");
        File file = dir.resolve("config.yaml").toFile();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CyclicBarrier gate = new CyclicBarrier(2);
        Thread[] threads = new Thread[2];
        for (int n = 0; n < threads.length; n++) {
            final String text = String.valueOf((char) ('A' + n)).repeat(131072);
            threads[n] = new Thread(() -> {
                try {
                    for (int i = 0; i < 100; i++) {
                        gate.await();
                        AtomicFiles.write(file, text);
                    }
                } catch (Throwable e) { failure.compareAndSet(null, e); gate.reset(); }
            });
            threads[n].start();
        }
        for (Thread thread : threads) thread.join(15000);
        for (Thread thread : threads) check(!thread.isAlive(), "writer blocked");
        if (failure.get() != null) throw new AssertionError("concurrent write", failure.get());
        String contents = Files.readString(file.toPath());
        check(contents.equals("A".repeat(131072)) || contents.equals("B".repeat(131072)),
                "partial file became visible");
        check(dir.toFile().list().length == 1, "temporary file leaked");
        Files.delete(file.toPath()); Files.delete(dir);
        System.out.println("  200 concurrent writes: no failures or partial files");
    }

    private static void profileReplacement() throws Exception {
        Path dir = Files.createTempDirectory("mihomod-profile-");
        File current = dir.resolve("profile.yaml").toFile();
        AtomicFiles.write(current, "original");
        try {
            AtomicFiles.replaceWithBackup(dir.resolve("missing").toFile(), current);
            throw new AssertionError("missing staged file accepted");
        } catch (IOException expected) {
            check(Files.readString(current.toPath()).equals("original"), "primary lost on failure");
        }
        File staged = AtomicFiles.stage(current);
        Files.writeString(staged.toPath(), "replacement");
        AtomicFiles.replaceWithBackup(staged, current);
        check(Files.readString(current.toPath()).equals("replacement"), "replacement missing");
        check(Files.readString(dir.resolve("profile.yaml.bak")).equals("original"), "backup lost");
        Files.delete(current.toPath()); Files.delete(dir.resolve("profile.yaml.bak")); Files.delete(dir);
    }

    private static void continuousLogs() {
        PendingLogs<Integer> pending = new PendingLogs<>(1500);
        int scheduled = 0;
        for (int i = 0; i < 100000; i++) if (pending.offer(i)) scheduled++;
        check(scheduled == 1, "continuous events postpone/reschedule flush");
        check(pending.drain(true).isEmpty(), "paused view changed");
        check(pending.offer(100000), "next flush was not scheduled");
        List<Integer> latest = pending.drain(false);
        check(latest.size() == 1500 && latest.get(0) == 98501
                && latest.get(1499) == 100000, "paused backlog was not bounded to latest logs");
        check(pending.drain(false).isEmpty(), "logs delivered twice");
        System.out.println("  100,000 continuous/paused log entries: bounded and flushable");
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void paging() {
        check(PagerMotion.target(.35f, 0, 50, 3) == 0, "short drag must return home");
        check(PagerMotion.target(.65f, 0, 50, 3) == 1, "long drag must change page");
        check(PagerMotion.target(.1f, 200, 50, 3) == 1, "quick short fling must advance");
        check(PagerMotion.target(.9f, -200, 50, 3) == 0, "reverse fling must return");
        check(PagerMotion.target(1.3f, 200, 50, 3) == 2, "interrupted motion must resume from position");
        check(PagerMotion.target(1.3f, -200, 50, 3) == 1, "reverse interrupted motion");
        check(PagerMotion.target(0, -200, 50, 3) == 0, "fling before first page");
        check(PagerMotion.target(2, 200, 50, 3) == 2, "fling after last page");
        check(PagerMotion.target(1, 0, 50, 3) == 1, "stationary page drifted");
        for (int step = 0; step <= 200; step++) {
            float position = step / 100f;
            float total = 0;
            float center = 0;
            for (int i = 0; i < 3; i++) {
                float weight = PagerMotion.weight(position, i);
                total += weight;
                center += weight * i;
            }
            check(Math.abs(total - 1f) < .0001f, "navigation fades out during swipe");
            check(Math.abs(center - position) < .0001f, "navigation lags behind page position");
        }
        System.out.println("  paging: drag/fling/reversal/edges and continuous navigation progress");
    }

    private static void relayNames() {
        String base = "hy2_jpzo1";
        check(base.equals(RelayNames.base(base + "{vhk1u}")), "explicit relay not recognized");
        for (String name : List.of(base + "_vhk1u", base + "_custom", base + "{}",
                base + "{ }", "{vhk1u}", base + "{vhk1u}tail", base + "{a}{b}",
                base + "{{vhk1u}}", base + "{vhk1u}\n"))
            check(RelayNames.base(name) == null, "ordinary or malformed name folded: " + name);
        List<String> names = List.of(base + "{vhk1u}", base, base + "_vhk1u",
                base + "{custom tag}", "missing{relay}");
        var groups = RelayNames.group(names);
        check(groups.size() == 2
                && groups.get(base).equals(List.of(base + "{vhk1u}", base + "{custom tag}"))
                && groups.get("missing").equals(List.of("missing{relay}")),
                "relay grouping/order changed");
        check(RelayNames.group(List.of(base + "{vhk1u}")).equals(Map.of(base, List.of(base + "{vhk1u}"))),
                "base-absent relay not folded");
        System.out.println("  relay names: explicit trailing braces always fold under base");
    }

    private static void latencyResults() {
        check(!LatencyResults.key("https://a/", "node").equals(
                LatencyResults.key("https://b/", "node")), "test URL not isolated");
        check(LatencyResults.value(null) == null && LatencyResults.value("0") == null
                && LatencyResults.value(-1) == null && LatencyResults.value(1.5) == null
                && LatencyResults.value(Double.NaN) == null, "invalid result became a timeout");
        check(LatencyResults.value(0) == 0 && LatencyResults.value(125L) == 125,
                "explicit latency result rejected");
        check(LatencyResults.probeFailed(504, "Timeout")
                && LatencyResults.probeFailed(503, "An error occurred in the delay test"),
                "Mihomo's failed-probe replies rejected");
        check(!LatencyResults.probeFailed(401, "Unauthorized")
                && !LatencyResults.probeFailed(504, "proxy upstream timeout")
                && !LatencyResults.probeFailed(500, "Timeout"), "API failure became a node timeout");
    }

    private static void selectionOrdering() {
        SelectionQueue queue = new SelectionQueue("A");
        check("B".equals(queue.choose("B")), "first PUT missing");
        check(queue.choose("C") == null && queue.choose("D") == null, "concurrent PUT dispatched");
        check("D".equals(queue.complete("B", false)) && "D".equals(queue.shown()),
                "earlier failure rolled back the latest choice");
        check(queue.complete("D", true) == null && !queue.running(), "queue did not settle");
        check("E".equals(queue.choose("E")), "next request missing");
        check(queue.complete("E", false) == null && "D".equals(queue.shown()), "rollback lost last confirmed choice");
        check("F".equals(queue.choose("F")) && queue.choose("D") == null, "return selection not queued");
        check("D".equals(queue.complete("F", true)), "return to original selection skipped");
        check(queue.complete("D", true) == null && !queue.running(), "return selection did not settle");
        System.out.println("  rapid choices: serialized, coalesced, and rolled back safely");
    }

    private static void readinessTimeout() throws Exception {
        Process process = new ProcessBuilder("sleep", "5").start();
        try {
            check(CoreReadiness.await(process, () -> true, () -> true, 1000), "ready core rejected");
            long started = System.nanoTime();
            try {
                CoreReadiness.await(process, () -> false, () -> true, 30);
                throw new AssertionError("living unready core accepted");
            } catch (TimeoutException expected) {
                check(System.nanoTime() - started < 1_000_000_000L, "timeout waited for process exit");
            }
            check(!CoreReadiness.await(process, () -> false, () -> false, 1000), "cancel ignored");
        } finally {
            process.destroyForcibly(); process.waitFor();
        }
        System.out.println("  living unready core: bounded timeout and cancellation");
    }

    private static void accentPalettes() {
        // The built-in blue round-trips through Lab, and its tone is where the palette puts it.
        int blue = 0xFF3A5BC7;
        double[] lch = Palette.lch(blue);
        check(Math.abs(Palette.fromLch(lch[0], lch[1], lch[2]) - blue) == 0, "Lab round trip");
        int[] seeds = {0xFF3A5BC7, 0xFF00897B, 0xFF2E7D32, 0xFFB08900, 0xFFE0661A, 0xFFC62828,
                0xFFC2185B, 0xFF6A3FB5};
        for (int seed : seeds) {
            for (boolean dark : new boolean[]{false, true}) {
                int[] palette = Palette.of(seed, dark);
                check(palette.length == Palette.ROLES, "palette has every role");
                // Text on its background keeps at least the WCAG AA ratio for body text.
                check(contrast(palette[Palette.PRIMARY], palette[Palette.ON_PRIMARY]) >= 4.5,
                        "on-primary contrast " + Integer.toHexString(seed) + " dark=" + dark);
                check(contrast(palette[Palette.PRIMARY_CONTAINER], palette[Palette.ON_PRIMARY_CONTAINER]) >= 4.5,
                        "container contrast " + Integer.toHexString(seed) + " dark=" + dark);
                check(contrast(palette[Palette.SURFACE], palette[Palette.ON_SURFACE]) >= 7,
                        "surface contrast " + Integer.toHexString(seed) + " dark=" + dark);
                check(contrast(palette[Palette.SURFACE], palette[Palette.ON_SURFACE_VARIANT]) >= 4.5,
                        "variant contrast " + Integer.toHexString(seed) + " dark=" + dark);
                // The accent keeps its hue rather than drifting into grey.
                double[] primary = Palette.lch(palette[Palette.PRIMARY]);
                check(primary[1] > 25, "primary keeps chroma " + Integer.toHexString(seed));
            }
        }
    }

    private static double contrast(int a, int b) {
        double la = luminance(a);
        double lb = luminance(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    private static double luminance(int argb) {
        double total = 0;
        double[] weights = {0.2126, 0.7152, 0.0722};
        for (int i = 0; i < 3; i++) {
            double c = ((argb >> (16 - 8 * i)) & 0xFF) / 255.0;
            c = c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
            total += weights[i] * c;
        }
        return total;
    }

    private static void profileList() {
        Profiles profiles = new Profiles();
        Profiles.Entry first = profiles.add("example.com", " https://example.com/sub ");
        check("https://example.com/sub".equals(first.url) && first.remote(), "url trimmed, remote");
        Profiles.Entry second = profiles.add("Example.com", "");
        check("Example.com 2".equals(second.name), "names unique case-insensitively");
        check(!second.remote(), "no url is a local file");
        check(!first.id.equals(second.id) && first.id.matches("p[0-9a-z]+"), "ids distinct and file-safe");
        check("Profile".equals(profiles.uniqueName("  ")), "blank name gets a default");
        profiles.active = first.id;
        check(!profiles.canRemove(first.id), "profile in use can't be removed");
        boolean refused = false;
        try {
            profiles.remove(first.id);
        } catch (IllegalStateException e) {
            refused = true;
        }
        check(refused && profiles.get(first.id) != null, "remove of profile in use refused");
        profiles.remove(second.id);
        check(profiles.list.size() == 1 && profiles.get(second.id) == null, "other profile removed");
        check(profiles.active() == first, "active entry");
        check("example.com".equals(Profiles.nameForUrl("https://www.example.com/a?b=c")), "name from url");
        check("".equals(Profiles.nameForUrl("not a url")), "no name from junk");
        check("work".equals(Profiles.nameForFile("primary:Download/work.YAML")), "name from file");
        check("a.b".equals(Profiles.nameForFile("a.b.yml")), "only the yaml extension goes");
    }

    private static void profileDownloadOptions() throws Exception {
        java.util.Map<String, String> headers = ProfileDownload.parseHeaders(
                "# comment\n\nAuthorization: Bearer a:b\nuser-agent: one\nUser-Agent:  two \n");
        check(headers.size() == 2, "headers deduplicate case-insensitively");
        check("Bearer a:b".equals(headers.get("Authorization")), "header value keeps colons");
        check("two".equals(headers.get("User-Agent")) && !headers.containsKey("user-agent"),
                "later header wins");
        for (String bad : new String[]{"NoColon", ": value", "Bad Name: x", "X: a\u0001b"}) {
            boolean rejected = false;
            try {
                ProfileDownload.parseHeaders(bad);
            } catch (IllegalArgumentException e) {
                rejected = true;
            }
            check(rejected, "rejects header " + bad);
        }
        check(ProfileDownload.parseHeaders("").isEmpty(), "empty headers");

        java.net.Proxy http = ProfileDownload.parseProxy("127.0.0.1:7890");
        check(http.type() == java.net.Proxy.Type.HTTP, "bare proxy is HTTP");
        java.net.InetSocketAddress address = (java.net.InetSocketAddress) http.address();
        check(address.getHostString().equals("127.0.0.1") && address.getPort() == 7890, "proxy address");
        java.net.Proxy socks = ProfileDownload.parseProxy("socks5://[::1]:1080/");
        check(socks.type() == java.net.Proxy.Type.SOCKS, "socks5 scheme");
        check(((java.net.InetSocketAddress) socks.address()).getHostString().equals("::1"), "IPv6 host");
        check(ProfileDownload.parseProxy(" ") == java.net.Proxy.NO_PROXY, "empty proxy");
        for (String bad : new String[]{"ftp://h:1", "host", "host:0", "host:70000", "u@host:1", ":80"}) {
            boolean rejected = false;
            try {
                ProfileDownload.parseProxy(bad);
            } catch (IllegalArgumentException e) {
                rejected = true;
            }
            check(rejected, "rejects proxy " + bad);
        }
        check(ProfileDownload.coreProxy(0, 0, 0) == null, "no core port");
        check(ProfileDownload.coreProxy(7892, 7890, 7891).type() == java.net.Proxy.Type.HTTP
                && ((java.net.InetSocketAddress) ProfileDownload.coreProxy(7892, 7890, 7891).address())
                .getPort() == 7892, "mixed port preferred");
        check(ProfileDownload.coreProxy(0, 0, 7891).type() == java.net.Proxy.Type.SOCKS, "socks fallback");

        long[] last = {-1, -1};
        long[] finished = {-1};
        ProfileDownload.Progress progress = new ProfileDownload.Progress() {
            @Override public void update(long read, long total) {
                last[0] = read;
                last[1] = total;
            }

            @Override public void finished(long read) { finished[0] = read; }
        };
        byte[] body = new byte[300000];
        try (java.io.InputStream input = new ProfileDownload.Counting(
                new java.io.ByteArrayInputStream(body), body.length, progress)) {
            byte[] buffer = new byte[16384];
            while (input.read(buffer) != -1) { }
            input.read(buffer);
        }
        check(last[0] == body.length && last[1] == body.length, "final progress reported");
        check(finished[0] == body.length, "finish reported once with the full size");
    }
}
