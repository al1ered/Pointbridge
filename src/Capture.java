import java.io.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Screenshots for feedback: the PC's screen with grim, and web pages with headless Chrome driven over the DevTools
 * protocol (a private temporary profile, the page loaded at a chosen size, optionally measured and captured whole).
 * Blocking; run off the UI thread.
 */
final class Capture {
    static final int MIN_WIDTH = 320, MAX_WIDTH = 3840, MIN_HEIGHT = 240, MAX_HEIGHT = 4320, MAX_FULL_HEIGHT = 16384;
    private static final List<String> BROWSERS = List.of("google-chrome-stable", "google-chrome", "chromium", "chromium-browser", "microsoft-edge-stable", "brave-browser");

    /** A capture that couldn't be taken; the message is shown to the user. */
    static final class Failed extends Exception {
        Failed(String message) { super(message); }
    }

    private Capture() {}

    static boolean onPath(String tool) {
        String path = System.getenv("PATH");
        if (path == null) return false;
        for (String dir : path.split(File.pathSeparator)) if (!dir.isEmpty() && Files.isExecutable(Path.of(dir, tool))) return true;
        return false;
    }

    static String browser() {
        for (String b : BROWSERS) if (onPath(b)) return b;
        return null;
    }

    /** "screen-20260914-181502.png". */
    static String screenName() { return "screen-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".png"; }

    /** "page-localhost-3000.png". */
    static String pageName(String url) {
        String host;
        try {
            URI uri = URI.create(url);
            host = uri.getHost() == null ? "page" : uri.getHost() + (uri.getPort() > 0 ? "-" + uri.getPort() : "");
        } catch (IllegalArgumentException e) {
            host = "page";
        }
        return "page-" + host.replaceAll("[^A-Za-z0-9.-]", "-") + ".png";
    }

    /** PNG bytes of the whole screen (every output). */
    static byte[] screen() throws Failed {
        if (onPath("grim") && System.getenv("WAYLAND_DISPLAY") != null) {
            byte[] png = Attachments.run(List.of("grim", "-t", "png", "-"), 20, 512L << 20);
            if (png == null || png.length == 0) throw new Failed("grim couldn't take a screenshot.");
            return png;
        }
        if (onPath("import") && System.getenv("DISPLAY") != null) {
            byte[] png = Attachments.run(List.of("import", "-window", "root", "png:-"), 20, 512L << 20);
            if (png == null || png.length == 0) throw new Failed("ImageMagick couldn't take a screenshot.");
            return png;
        }
        throw new Failed("Screenshots need grim on Wayland (or ImageMagick's import on X11).");
    }

    /** Checks a page address: http or https with a host. Returns the trimmed URL. */
    static String checkUrl(String url) throws Failed {
        String u = url == null ? "" : url.strip();
        if (!u.contains("://")) u = (u.startsWith("localhost") || u.matches("^\\d+\\.\\d+\\.\\d+\\.\\d+.*") ? "http://" : "https://") + u;
        try {
            URI uri = URI.create(u);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!scheme.equals("http") && !scheme.equals("https")) throw new Failed("Only http and https pages can be captured.");
            if (uri.getHost() == null || uri.getHost().isBlank()) throw new Failed("That address has no host.");
            return u;
        } catch (IllegalArgumentException e) {
            throw new Failed("That isn't a web address.");
        }
    }

    /**
     * PNG bytes of a web page rendered at {@code width} × {@code height} CSS pixels, or its whole height when
     * {@code full} (up to 16384 px). Waits for the load event (at most 30 s) and a moment for late layout.
     */
    static byte[] page(String url, int width, int height, boolean full) throws Failed {
        String address = checkUrl(url);
        String browser = browser();
        if (browser == null) throw new Failed("Capturing pages needs Chrome or Chromium installed.");
        int w = Math.max(MIN_WIDTH, Math.min(MAX_WIDTH, width)), h = Math.max(MIN_HEIGHT, Math.min(MAX_HEIGHT, height));
        Path profile = null;
        Process process = null;
        try {
            profile = Files.createTempDirectory("pointbridge-chrome-");
            process = new ProcessBuilder(browser, "--headless=new", "--disable-gpu", "--hide-scrollbars", "--no-first-run", "--no-default-browser-check",
                    "--disable-extensions", "--mute-audio", "--remote-debugging-port=0", "--user-data-dir=" + profile, "--window-size=" + w + "," + h, "about:blank")
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            process.getOutputStream().close();
            String endpoint = devtoolsEndpoint(process);
            try (Session session = Session.open(endpoint)) {
                Map<String, Object> target = session.call(null, "Target.createTarget", "{\"url\":\"about:blank\"}", 15);
                String targetId = Json.str(target, "targetId");
                String sessionId = Json.str(session.call(null, "Target.attachToTarget", "{\"targetId\":" + Conversations.quote(targetId) + ",\"flatten\":true}", 15), "sessionId");
                session.call(sessionId, "Page.enable", "{}", 15);
                metrics(session, sessionId, w, h);
                CompletableFuture<Void> loaded = session.awaitEvent(sessionId, "Page.loadEventFired");
                Map<String, Object> nav = session.call(sessionId, "Page.navigate", "{\"url\":" + Conversations.quote(address) + "}", 30);
                String error = Json.str(nav, "errorText");
                if (error != null && !error.isBlank()) throw new Failed("The page didn't load: " + error.replaceFirst("^net::", ""));
                try {
                    loaded.get(30, TimeUnit.SECONDS);
                } catch (TimeoutException e) {
                    // A page still streaming something is captured as it is.
                }
                Thread.sleep(600);
                if (full) {
                    Map<String, Object> measured = session.call(sessionId, "Runtime.evaluate",
                            "{\"expression\":\"Math.max(document.documentElement.scrollHeight, document.body ? document.body.scrollHeight : 0)\",\"returnByValue\":true}", 15);
                    Double tall = Json.num(measured, "result", "value");
                    if (tall != null && tall > h) {
                        metrics(session, sessionId, w, (int) Math.min(MAX_FULL_HEIGHT, Math.ceil(tall)));
                        Thread.sleep(400);
                    }
                }
                Map<String, Object> shot = session.call(sessionId, "Page.captureScreenshot", "{\"format\":\"png\"" + (full ? ",\"captureBeyondViewport\":true" : "") + "}", 60);
                String data = Json.str(shot, "data");
                if (data == null) throw new Failed("Chrome returned no screenshot.");
                try { session.call(null, "Browser.close", "{}", 5); } catch (Failed ignored) { /* killed below */ }
                return Base64.getDecoder().decode(data);
            }
        } catch (IOException e) {
            throw new Failed("Chrome couldn't capture the page: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Failed("Interrupted");
        } catch (ExecutionException e) {
            throw new Failed("Chrome couldn't capture the page: " + e.getCause());
        } finally {
            if (process != null) {
                process.destroy();
                try {
                    if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroyForcibly();
                } catch (InterruptedException e) {
                    process.destroyForcibly();
                    Thread.currentThread().interrupt();
                }
            }
            if (profile != null) Attachments.deleteTree(profile);
        }
    }

    private static void metrics(Session session, String sessionId, int w, int h) throws Failed, InterruptedException {
        session.call(sessionId, "Emulation.setDeviceMetricsOverride",
                "{\"width\":" + w + ",\"height\":" + h + ",\"deviceScaleFactor\":1,\"mobile\":false}", 15);
    }

    private static final Pattern LISTENING = Pattern.compile("DevTools listening on (ws://\\S+)");

    /** Reads Chrome's stderr until it prints its DevTools address; the rest is drained in the background. */
    private static String devtoolsEndpoint(Process process) throws Failed {
        CompletableFuture<String> found = new CompletableFuture<>();
        StringBuilder log = new StringBuilder();
        Thread.ofVirtual().start(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    Matcher m = LISTENING.matcher(line);
                    if (m.find()) found.complete(m.group(1));
                    else if (!found.isDone() && log.length() < 4000) log.append(line).append('\n');
                }
            } catch (IOException ignored) {
                // Chrome exited
            }
            found.complete(null);
        });
        try {
            String endpoint = found.get(25, TimeUnit.SECONDS);
            if (endpoint == null) throw new Failed("Chrome didn't start" + (log.isEmpty() ? "." : ": " + RunnerPrompts.oneLine(log.toString(), 200)));
            return endpoint;
        } catch (TimeoutException e) {
            throw new Failed("Chrome didn't start within 25 seconds.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Failed("Interrupted");
        } catch (ExecutionException e) {
            throw new Failed("Chrome didn't start: " + e.getCause());
        }
    }

    /** One DevTools WebSocket: numbered calls answered by id, events matched by method and session. */
    private static final class Session implements WebSocket.Listener, AutoCloseable {
        private final Map<Integer, CompletableFuture<Map<String, Object>>> calls = new ConcurrentHashMap<>();
        private final Map<String, CompletableFuture<Void>> events = new ConcurrentHashMap<>();
        private final AtomicInteger ids = new AtomicInteger();
        private final StringBuilder partial = new StringBuilder();
        private WebSocket socket;
        private volatile Throwable failure;

        static Session open(String endpoint) throws Failed {
            Session s = new Session();
            try {
                s.socket = HttpClient.newHttpClient().newWebSocketBuilder().connectTimeout(java.time.Duration.ofSeconds(10))
                        .buildAsync(URI.create(endpoint), s).get(15, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new Failed("Couldn't talk to Chrome: " + e.getMessage());
            }
            return s;
        }

        Map<String, Object> call(String sessionId, String method, String params, long timeoutSeconds) throws Failed, InterruptedException {
            int id = ids.incrementAndGet();
            CompletableFuture<Map<String, Object>> answer = new CompletableFuture<>();
            calls.put(id, answer);
            String message = "{\"id\":" + id + (sessionId == null ? "" : ",\"sessionId\":" + Conversations.quote(sessionId)) + ",\"method\":" + Conversations.quote(method) + ",\"params\":" + params + "}";
            synchronized (this) { socket.sendText(message, true).join(); }
            try {
                Map<String, Object> reply = answer.get(timeoutSeconds, TimeUnit.SECONDS);
                if (reply.get("error") != null) throw new Failed("Chrome refused " + method + ": " + Json.strOr(reply, "unknown error", "error", "message"));
                Map<String, Object> result = Json.map(reply, "result");
                return result == null ? Map.of() : result;
            } catch (TimeoutException e) {
                throw new Failed("Chrome didn't answer " + method + " in time.");
            } catch (ExecutionException e) {
                throw new Failed("Chrome closed the connection.");
            } finally {
                calls.remove(id);
            }
        }

        CompletableFuture<Void> awaitEvent(String sessionId, String method) {
            return events.computeIfAbsent(sessionId + "/" + method, k -> new CompletableFuture<>());
        }

        @Override public void onOpen(WebSocket webSocket) { webSocket.request(1); }

        @Override public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                String text = partial.toString();
                partial.setLength(0);
                Map<String, Object> message = Json.object(text);
                if (message != null) {
                    Double id = Json.num(message, "id");
                    if (id != null) {
                        CompletableFuture<Map<String, Object>> answer = calls.get(id.intValue());
                        if (answer != null) answer.complete(message);
                    } else if (message.get("method") instanceof String method) {
                        CompletableFuture<Void> waiting = events.get(Json.strOr(message, "null", "sessionId") + "/" + method);
                        if (waiting != null) waiting.complete(null);
                    }
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            calls.values().forEach(c -> c.completeExceptionally(new IOException("closed")));
            return null;
        }

        @Override public void onError(WebSocket webSocket, Throwable error) {
            failure = error;
            calls.values().forEach(c -> c.completeExceptionally(error));
        }

        @Override public void close() {
            try { socket.abort(); } catch (RuntimeException ignored) { /* already closed */ }
        }
    }
}
