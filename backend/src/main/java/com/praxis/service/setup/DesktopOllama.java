package com.praxis.service.setup;

import com.praxis.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The desktop app's Ollama. Java owns it, not the window. In this order:
 * <ol>
 *   <li>One already answering on 11434 (the player's own, running): used, never stopped.</li>
 *   <li>Ollama installed but not running: its ollama.exe is started on our port, with the player's
 *       existing models, and stopped with Praxis.</li>
 *   <li>Neither: the private copy Settings → "Set up AI" downloaded into the data folder, with its
 *       models beside it.</li>
 * </ol>
 * An installed Ollama older than the oldest version tested with Praxis's models is not used.
 */
@Component
@ConditionalOnProperty(prefix = "praxis-chess", name = "install", havingValue = "desktop")
public class DesktopOllama {

    private static final Logger log = LoggerFactory.getLogger(DesktopOllama.class);

    /** The oldest Ollama these models were tested with (the dev setup's). */
    public static final String MIN_VERSION = "0.23.1";
    /** Our own port, away from the usual 11434. */
    public static final int PORT = 11436;
    public static final String SHARED_URL = "http://127.0.0.1:11434";
    private static final String OWN_URL = "http://127.0.0.1:" + PORT;
    private static final Pattern VERSION = Pattern.compile("(\\d+)\\.(\\d+)\\.(\\d+)");

    public enum Source { SHARED, INSTALLED, PRIVATE, NONE }

    /** What the AI card shows about Ollama. {@code tooOld}: the one found is older than {@link #MIN_VERSION}. */
    public record State(Source source, boolean running, String version, boolean tooOld, String error) {}

    private final String baseUrl;
    private final Path data;

    private volatile Process process;
    private volatile Source source = Source.NONE;
    private volatile String version;
    private volatile boolean tooOld;
    private volatile String error;

    public DesktopOllama(AppProperties props) {
        this.baseUrl = props.ollama() == null ? OWN_URL : props.ollama().baseUrl();
        String d = System.getenv("PRAXIS_DATA");
        this.data = d == null || d.isBlank() ? null : Path.of(d);
    }

    /**
     * Before Spring starts: the address every AI client uses for the whole run. The player's own
     * running Ollama if it answers, else our port, where ours starts now or once it is set up.
     */
    public static void chooseUrl() {
        if (System.getenv("PRAXIS_DATA") == null) return;   // not the desktop app
        String shared = System.getenv().getOrDefault("PRAXIS_OLLAMA_SHARED", SHARED_URL);
        String url = answers(shared) != null ? shared : OWN_URL;
        System.setProperty("praxis-chess.ollama.base-url", url);
    }

    /** The private copy's folder and its models' folder, in the data folder. */
    public Path privateDir() {
        return data == null ? null : data.resolve("ollama");
    }

    public Path privateModels() {
        return data == null ? null : data.resolve("models");
    }

    public Path dataDir() {
        return data;
    }

    public boolean shared() {
        return !baseUrl.equals(OWN_URL);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        Thread t = new Thread(this::start, "desktop-ollama");
        t.setDaemon(true);
        t.start();
    }

    /** Finds and starts an Ollama, as described above. Safe to call again after "Set up AI". */
    public synchronized State start() {
        error = null;
        if (shared()) {
            source = Source.SHARED;
            version = answers(baseUrl);
            tooOld = version != null && older(version, MIN_VERSION);
            if (tooOld) log.warn("[ollama] the running Ollama {} is older than {}", version, MIN_VERSION);
            return state();
        }
        if (running()) return state();

        Path installed = installedExe();
        if (installed != null) {
            String v = exeVersion(installed);
            if (v != null && older(v, MIN_VERSION)) {
                log.info("[ollama] installed Ollama {} is older than {}: not used", v, MIN_VERSION);
                tooOld = true;
            } else if (launch(installed, null, Source.INSTALLED)) {
                tooOld = false;
                return state();
            }
        }
        Path own = privateDir() == null ? null : privateDir().resolve("ollama.exe");
        if (own != null && Files.isRegularFile(own) && launch(own, privateModels(), Source.PRIVATE)) {
            return state();
        }
        if (installed == null && (own == null || !Files.exists(own))) source = Source.NONE;
        return state();
    }

    public State state() {
        boolean up = running();
        return new State(source, up, up ? version : null, tooOld, error);
    }

    /** True when our address answers. */
    public boolean running() {
        String v = answers(baseUrl);
        if (v != null) version = v;
        return v != null;
    }

    private boolean launch(Path exe, Path models, Source as) {
        try {
            Files.createDirectories(logs());
            ProcessBuilder pb = new ProcessBuilder(exe.toString(), "serve")
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(logs().resolve("ollama.log").toFile()));
            Map<String, String> env = pb.environment();
            env.put("OLLAMA_HOST", "127.0.0.1:" + PORT);
            if (models != null) {
                Files.createDirectories(models);
                env.put("OLLAMA_MODELS", models.toString());
            }   // else the player's own setting (OLLAMA_MODELS passed on by the window), or Ollama's default
            process = pb.start();
            source = as;   // already, so the card never shows "none" while it starts
            for (int i = 0; i < 60; i++) {
                if (!process.isAlive()) {
                    source = Source.NONE;
                    error = "Ollama stopped as it started (exit code " + process.exitValue() + "); see ollama.log";
                    log.warn("[ollama] {}", error);
                    return false;
                }
                String v = answers(OWN_URL);
                if (v != null) {
                    version = v;
                    log.info("[ollama] started {} Ollama {} on port {}", as.name().toLowerCase(), v, PORT);
                    return true;
                }
                Thread.sleep(500);
            }
            error = "Ollama did not answer within 30 s; see ollama.log";
            stop();
            return false;
        } catch (IOException e) {
            error = "Ollama could not start: " + e.getMessage();
            log.warn("[ollama] {}", error);
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Stops the Ollama this app started (and the model runners it started), never the player's own. */
    @PreDestroy
    public synchronized void stop() {
        Process p = process;
        process = null;
        if (p == null) return;
        // The model runners it started hold its files open until they have really ended: wait for them too.
        List<ProcessHandle> all = new ArrayList<>(p.descendants().toList());
        all.add(p.toHandle());
        all.forEach(ProcessHandle::destroy);
        waitGone(all);
        if (source != Source.SHARED) source = Source.NONE;
        log.info("[ollama] stopped");
    }

    /** Waits up to 5 s for processes to end, then ends the rest forcibly and waits again. */
    static void waitGone(List<ProcessHandle> processes) {
        for (boolean forced : new boolean[]{false, true}) {
            long deadline = System.nanoTime() + 5_000_000_000L;
            for (ProcessHandle h : processes) {
                try {
                    long left = Math.max(1, deadline - System.nanoTime());
                    h.onExit().get(left, java.util.concurrent.TimeUnit.NANOSECONDS);
                } catch (Exception e) {
                    if (forced) continue;
                }
            }
            if (processes.stream().noneMatch(ProcessHandle::isAlive)) return;
            if (!forced) processes.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
        }
    }

    /** Ends any process still running from {@code dir} (a runner left by an earlier run), before its files go. */
    static void endProcessesIn(Path dir) {
        if (dir == null) return;
        Path root = dir.toAbsolutePath().normalize();
        List<ProcessHandle> found = ProcessHandle.allProcesses()
                .filter(h -> h.info().command().map(c -> Path.of(c).toAbsolutePath().normalize().startsWith(root)).orElse(false))
                .toList();
        found.forEach(ProcessHandle::destroy);
        waitGone(found);
    }

    /** Ollama's version when it answers at {@code url}, else null. */
    static String answers(String url) {
        try {
            HttpResponse<String> r = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(800)).build()
                    .send(HttpRequest.newBuilder(URI.create(url + "/api/version")).timeout(Duration.ofSeconds(2)).GET().build(),
                            HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) return null;
            Matcher m = VERSION.matcher(r.body());
            return m.find() ? m.group() : "unknown";
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /** ollama.exe of an installed Ollama, if any. PRAXIS_OLLAMA_INSTALLED overrides ("none" for no install). */
    Path installedExe() {
        String override = System.getenv("PRAXIS_OLLAMA_INSTALLED");
        if (override != null && !override.isBlank()) {
            if (override.equalsIgnoreCase("none")) return null;
            Path p = Path.of(override);
            return Files.isRegularFile(p) ? p : null;
        }
        List<Path> places = new ArrayList<>();
        String local = System.getenv("LOCALAPPDATA");
        if (local != null) places.add(Path.of(local, "Programs", "Ollama", "ollama.exe"));
        String pf = System.getenv("ProgramFiles");
        if (pf != null) places.add(Path.of(pf, "Ollama", "ollama.exe"));
        return places.stream().filter(Files::isRegularFile).findFirst().orElse(null);
    }

    /** "ollama --version" prints the client version even with no server running. */
    private static String exeVersion(Path exe) {
        try {
            Process p = new ProcessBuilder(exe.toString(), "--version").redirectErrorStream(true).start();
            p.getOutputStream().close();
            if (!p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return null;
            }
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            Matcher m = VERSION.matcher(out);
            String last = null;
            while (m.find()) last = m.group();
            return last;
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /** a &lt; b, comparing major.minor.patch; an unreadable version counts as new enough. */
    static boolean older(String a, String b) {
        Matcher x = VERSION.matcher(a == null ? "" : a);
        Matcher y = VERSION.matcher(b);
        if (!x.find() || !y.find()) return false;
        for (int i = 1; i <= 3; i++) {
            int c = Integer.compare(Integer.parseInt(x.group(i)), Integer.parseInt(y.group(i)));
            if (c != 0) return c < 0;
        }
        return false;
    }

    private Path logs() {
        String l = System.getenv("PRAXIS_LOGS");
        return l == null || l.isBlank() ? Path.of("logs") : Path.of(l);
    }
}
