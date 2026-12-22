package com.praxis.service.setup;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.praxis.config.AppProperties;
import com.praxis.dto.SetupDto.Model;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Settings → AI models → "Set up AI" in the desktop app: what docker/models/pull_models.py
 * does for the Docker install, plus Ollama itself when this PC has none. Nothing downloads
 * without that click.
 * <ul>
 *   <li>Ollama: the pinned Windows release, checked against its SHA-256, unpacked into the
 *       data folder; the archive is deleted after.</li>
 *   <li>Ollama models: pulled by name through /api/pull.</li>
 *   <li>The commentary model: built, not pulled (its Modelfile carries the training template),
 *       from the pinned Hugging Face release, the GGUF checked against its SHA-256.</li>
 * </ul>
 * Downloads resume where they stopped; anything present is skipped. Progress rows are the
 * same shape as the Docker install's models.json, so the checklist draws the same bars.
 */
@Component
@ConditionalOnProperty(prefix = "praxis-chess", name = "install", havingValue = "desktop")
public class DesktopAiSetup {

    private static final Logger log = LoggerFactory.getLogger(DesktopAiSetup.class);

    // The one tested Ollama for Windows (desktop plan, Phase 5).
    static final String OLLAMA_VERSION = "0.40.25";
    static final String OLLAMA_URL = "https://github.com/ollama/ollama/releases/download/v" + OLLAMA_VERSION
            + "/ollama-windows-amd64.zip";
    static final String OLLAMA_SHA256 = "200af8fb0c11526e1f35fff6302edd18908e571da77d30a228eeed49a73b0ec1";
    static final long OLLAMA_BYTES = 1_808_745_969L;
    static final String OLLAMA_ROW = "Ollama";

    // The commentary model, as pull_models.py builds it.
    static final String HF_REPO = "praxis-chess/praxis-chess-reasoner-qwen3.5-2b-GGUF";
    static final String HF_REV = "v1.0";
    static final String GGUF = "praxis-chess-reasoner-qwen3.5-2b-Q4_K_M.gguf";
    static final String GGUF_SHA256 = "120b35e4416217761dd050eca57d3013bd4206a677022922ed9f8b4372360770";
    static final long GGUF_BYTES = 1_274_396_192L;

    /** Download sizes of the models Praxis is configured for; others are sized as Ollama reports them. */
    static final Map<String, Long> KNOWN_BYTES = Map.of("qwen3:4b-instruct", 2_497_293_803L);

    /** Room needed when Ollama itself is downloaded too: the archive and the unpacked copy side by side. */
    static final long SPACE_WITH_OLLAMA = 12_000_000_000L;

    private static final String UA = "praxis-chess-desktop/1.0";

    public enum Choice { ASK, LATER, NEVER }

    /**
     * What the AI card shows.
     *
     * @param state      ready (every model there), needed (Set up AI would do something), working, off (Not on this PC)
     * @param downloads  what Set up AI would download, with sizes
     * @param freeBytes  free space on the data folder's drive
     * @param needBytes  room Set up AI needs
     * @param removable  bytes of the private Ollama and its models ("Remove AI files"); 0 when none
     */
    public record Plan(String state, Choice choice, DesktopOllama.State ollama, List<Download> downloads,
                       long totalBytes, long freeBytes, long needBytes, List<Model> rows, String error,
                       long removable) {}

    public record Download(String name, String role, long bytes) {}

    private final DesktopOllama ollama;
    private final ObjectProvider<SetupStatusService> setup;
    private final String commentaryModel;
    private final ObjectMapper json = new ObjectMapper();

    private final Map<String, Model> rows = new LinkedHashMap<>();
    private volatile boolean working;
    private volatile boolean later;
    private volatile String error;
    private long lastWrite;

    public DesktopAiSetup(DesktopOllama ollama, ObjectProvider<SetupStatusService> setup, AppProperties props) {
        this.ollama = ollama;
        this.setup = setup;
        this.commentaryModel = props.ollama() == null ? null : props.ollama().commentaryModel();
    }

    // ── what is there, what is needed ───────────────────────────────────────

    public Plan plan() {
        DesktopOllama.State o = ollama.state();
        Map<String, String> wanted = wanted();
        Set<String> installed = o.running() ? installedModels() : Set.of();
        List<Download> downloads = new ArrayList<>();
        // Ollama is downloaded only when none can run here: an installed one that starts is enough.
        boolean needOllama = !o.running() && !privateInstalled()
                && (ollama.installedExe() == null || o.tooOld() || o.error() != null);
        if (needOllama) downloads.add(new Download(OLLAMA_ROW, "Runs the AI models on this computer", OLLAMA_BYTES));
        for (var e : wanted.entrySet()) {
            if (installed.contains(normalise(e.getKey()))) continue;
            long bytes = e.getKey().equals(commentaryModel) ? GGUF_BYTES : KNOWN_BYTES.getOrDefault(e.getKey(), 0L);
            downloads.add(new Download(e.getKey(), e.getValue(), bytes));
        }
        long total = downloads.stream().mapToLong(Download::bytes).sum();
        long need = needOllama ? SPACE_WITH_OLLAMA : total + total / 5 + 1_000_000_000L;
        Choice choice = choice();
        String state = working ? "working"
                : downloads.isEmpty() && o.running() ? "ready"
                : choice == Choice.NEVER ? "off" : "needed";
        return new Plan(state, later && choice == Choice.ASK ? Choice.LATER : choice, o, downloads, total,
                freeSpace(), need, rows(), error, removableBytes());
    }

    /** Progress rows by normalised model name, for the setup checklist; Ollama's own row included. */
    public Map<String, Model> progress() {
        Map<String, Model> out = new HashMap<>();
        synchronized (rows) {
            rows.forEach((k, v) -> out.put(normalise(k), v));
        }
        return out;
    }

    public List<Model> rows() {
        synchronized (rows) {
            return List.copyOf(rows.values());
        }
    }

    public boolean working() {
        return working;
    }

    // ── the three choices ───────────────────────────────────────────────────

    public Choice choice() {
        Path f = choiceFile();
        try {
            if (f != null && Files.exists(f)) {
                String c = json.readTree(Files.readString(f)).path("choice").asText("ask");
                return c.equals("never") ? Choice.NEVER : Choice.ASK;
            }
        } catch (IOException e) {
            log.debug("[ai] {} unreadable: {}", f, e.getMessage());
        }
        return Choice.ASK;
    }

    /** "Later": asked again at the next start. "Not on this PC": kept until Set up AI is chosen. */
    public void choose(Choice c) {
        later = c == Choice.LATER;
        Path f = choiceFile();
        if (f == null) return;
        try {
            if (c == Choice.NEVER) Files.writeString(f, "{\"choice\":\"never\"}\n");
            else Files.deleteIfExists(f);
        } catch (IOException e) {
            log.warn("[ai] cannot save the choice: {}", e.getMessage());
        }
    }

    /** Starts "Set up AI" in the background. False when it already runs. */
    public synchronized boolean start() {
        if (working) return false;
        choose(Choice.ASK);
        working = true;
        error = null;
        Thread t = new Thread(() -> {
            try {
                run();
            } catch (Exception e) {
                error = e.getMessage();
                log.warn("[ai] set up failed: {}", e.getMessage(), e);
            } finally {
                working = false;
            }
        }, "desktop-ai-setup");
        t.setDaemon(true);
        t.start();
        return true;
    }

    private void run() throws Exception {
        Plan p = plan();
        synchronized (rows) {
            rows.clear();
            for (Download d : p.downloads()) {
                rows.put(d.name(), new Model(d.name(), d.role(), "waiting", 0, d.bytes(), null));
            }
        }
        if (p.downloads().isEmpty()) return;
        if (p.freeBytes() >= 0 && p.freeBytes() < p.needBytes()) {
            String msg = "Not enough free space: " + gb(p.needBytes()) + " GB needed, " + gb(p.freeBytes()) + " GB free";
            for (Download d : p.downloads()) set(d.name(), "failed", -1, -1, msg);
            throw new IOException(msg);
        }

        if (p.downloads().stream().anyMatch(d -> d.name().equals(OLLAMA_ROW))) {
            if (!installOllama()) throw new IOException("Ollama could not be set up");
        }
        if (!ollama.running()) {
            DesktopOllama.State s = ollama.start();
            if (!s.running()) {
                String msg = s.error() != null ? s.error() : "Ollama did not start";
                for (Download d : p.downloads()) {
                    if (!d.name().equals(OLLAMA_ROW)) set(d.name(), "failed", -1, -1, msg);
                }
                throw new IOException(msg);
            }
        }
        Set<String> installed = installedModels();
        int failures = 0;
        for (Download d : p.downloads()) {
            if (d.name().equals(OLLAMA_ROW)) continue;
            if (installed.contains(normalise(d.name()))) {
                set(d.name(), "present", d.bytes(), d.bytes(), null);
            } else if (d.name().equals(commentaryModel)) {
                failures += buildCommentary(d.name()) ? 0 : 1;
            } else {
                failures += pull(d.name()) ? 0 : 1;
            }
        }
        if (failures > 0) error = failures + " model(s) could not be set up; Set up AI tries again where it stopped";
    }

    // ── Ollama itself ───────────────────────────────────────────────────────

    private boolean installOllama() {
        Path dir = ollama.privateDir();
        Path downloads = ollama.dataDir().resolve("downloads");
        Path zip = downloads.resolve("ollama-windows-amd64-" + OLLAMA_VERSION + ".zip");
        try {
            Files.createDirectories(downloads);
            set(OLLAMA_ROW, "downloading", -1, OLLAMA_BYTES, "github.com/ollama/ollama v" + OLLAMA_VERSION);
            String sum = download(OLLAMA_URL, zip, OLLAMA_ROW, OLLAMA_BYTES);
            if (!sum.equalsIgnoreCase(OLLAMA_SHA256)) {
                Files.deleteIfExists(zip);
                set(OLLAMA_ROW, "failed", -1, -1, "The download does not match its published SHA-256; deleted. Try again.");
                return false;
            }
            set(OLLAMA_ROW, "creating", OLLAMA_BYTES, OLLAMA_BYTES, "unpacking");
            Path fresh = dir.resolveSibling("ollama.new");
            deleteTree(fresh);
            unzip(zip, fresh);
            if (!Files.isRegularFile(fresh.resolve("ollama.exe"))) {
                deleteTree(fresh);
                set(OLLAMA_ROW, "failed", -1, -1, "The archive holds no ollama.exe");
                return false;
            }
            deleteTree(dir);
            Files.move(fresh, dir);
            Files.deleteIfExists(zip);
            set(OLLAMA_ROW, "present", OLLAMA_BYTES, OLLAMA_BYTES, null);
            log.info("[ai] Ollama {} unpacked into {}", OLLAMA_VERSION, dir);
            return true;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            set(OLLAMA_ROW, "failed", -1, -1, "Download stopped: " + e.getMessage() + ". Set up AI resumes it.");
            return false;
        }
    }

    boolean privateInstalled() {
        Path d = ollama.privateDir();
        return d != null && Files.isRegularFile(d.resolve("ollama.exe"));
    }

    /** Extracts an archive, refusing any entry that would land outside the target folder. */
    static void unzip(Path zip, Path into) throws IOException {
        Files.createDirectories(into);
        Path root = into.toAbsolutePath().normalize();
        try (ZipFile z = new ZipFile(zip.toFile())) {
            for (ZipEntry e : java.util.Collections.list(z.entries())) {
                Path to = root.resolve(e.getName()).normalize();
                if (!to.startsWith(root)) throw new IOException("unsafe path in the archive: " + e.getName());
                if (e.isDirectory()) {
                    Files.createDirectories(to);
                    continue;
                }
                Files.createDirectories(to.getParent());
                try (InputStream in = z.getInputStream(e)) {
                    Files.copy(in, to, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    // ── models ──────────────────────────────────────────────────────────────

    private boolean pull(String name) {
        set(name, "downloading", 0, -1, null);
        log.info("[ai] pulling {}", name);
        Map<String, Long> totals = new HashMap<>();
        Map<String, Long> done = new HashMap<>();
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(base() + "/api/pull"))
                    .header("Content-Type", "application/json").timeout(Duration.ofHours(6))
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("model", name, "stream", true))))
                    .build();
            HttpResponse<Stream<String>> res = local().send(req, HttpResponse.BodyHandlers.ofLines());
            if (res.statusCode() != 200) throw new IOException("Ollama answered HTTP " + res.statusCode());
            try (Stream<String> lines = res.body()) {
                for (String raw : (Iterable<String>) lines::iterator) {
                    if (raw.isBlank()) continue;
                    JsonNode line = json.readTree(raw);
                    if (line.hasNonNull("error")) throw new IOException(line.path("error").asText());
                    String d = line.path("digest").asText(null);
                    if (d != null && line.path("total").asLong(0) > 0) {
                        totals.put(d, line.path("total").asLong());
                        done.put(d, line.path("completed").asLong(0));
                    }
                    set(name, "downloading", sum(done), sum(totals), line.path("status").asText(null));
                }
            }
        } catch (IOException e) {
            set(name, "failed", -1, -1, e.getMessage());
            log.warn("[ai] pulling {} failed: {}", name, e.getMessage());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        if (!installedModels().contains(normalise(name))) {
            set(name, "failed", -1, -1, "the pull finished but Ollama does not list the model");
            return false;
        }
        set(name, "present", sum(totals), sum(totals), null);
        log.info("[ai] {} ready", name);
        return true;
    }

    private boolean buildCommentary(String name) {
        String hf = "https://huggingface.co/" + HF_REPO + "/resolve/" + HF_REV;
        Path gguf = ollama.dataDir().resolve("downloads").resolve(GGUF);
        String digest = "sha256:" + GGUF_SHA256;
        set(name, "downloading", -1, GGUF_BYTES, "huggingface.co/" + HF_REPO + "@" + HF_REV);
        try {
            Files.createDirectories(gguf.getParent());
            Path modelfile = gguf.resolveSibling("Modelfile");
            download(hf + "/Modelfile", modelfile, name, -1);
            Map<String, Object> fields = parseModelfile(Files.readString(modelfile));
            Files.deleteIfExists(modelfile);
            if (!fields.containsKey("template")) throw new IOException("the release's Modelfile has no TEMPLATE");

            // Ollama may already hold this exact file (an earlier, cut-off run).
            boolean haveBlob = local().send(HttpRequest.newBuilder(URI.create(base() + "/api/blobs/" + digest))
                    .method("HEAD", HttpRequest.BodyPublishers.noBody()).timeout(Duration.ofSeconds(10)).build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode() == 200;
            if (!haveBlob) {
                log.info("[ai] downloading {} ({}@{})", GGUF, HF_REPO, HF_REV);
                String sum = download(hf + "/" + GGUF, gguf, name, GGUF_BYTES);
                if (!sum.equalsIgnoreCase(GGUF_SHA256)) {
                    Files.deleteIfExists(gguf);
                    throw new IOException("the download does not match the published SHA-256; deleted. Try again.");
                }
                set(name, "creating", GGUF_BYTES, GGUF_BYTES, "uploading to Ollama");
                HttpResponse<String> up = local().send(HttpRequest.newBuilder(URI.create(base() + "/api/blobs/" + digest))
                        .timeout(Duration.ofMinutes(30)).POST(HttpRequest.BodyPublishers.ofFile(gguf)).build(),
                        HttpResponse.BodyHandlers.ofString());
                if (up.statusCode() / 100 != 2) throw new IOException("Ollama refused the file: HTTP " + up.statusCode());
            }
            set(name, "creating", GGUF_BYTES, GGUF_BYTES, "ollama create");
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", name);
            body.put("files", Map.of(GGUF, digest));
            body.put("stream", false);
            body.putAll(fields);
            HttpResponse<String> created = local().send(HttpRequest.newBuilder(URI.create(base() + "/api/create"))
                    .header("Content-Type", "application/json").timeout(Duration.ofMinutes(30))
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),
                    HttpResponse.BodyHandlers.ofString());
            if (created.statusCode() != 200) throw new IOException("ollama create: HTTP " + created.statusCode() + " " + created.body());
        } catch (IOException e) {
            set(name, "failed", -1, -1, e.getMessage());
            log.warn("[ai] building {} failed: {}", name, e.getMessage());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        if (!installedModels().contains(normalise(name))) {
            set(name, "failed", -1, -1, "create finished but Ollama does not list the model");
            return false;
        }
        try {
            Files.deleteIfExists(gguf);
        } catch (IOException ignored) {
            // removed with "Remove AI files"
        }
        set(name, "present", GGUF_BYTES, GGUF_BYTES, null);
        log.info("[ai] {} ready", name);
        return true;
    }

    /** TEMPLATE, SYSTEM and PARAMETER lines → the fields /api/create takes (as pull_models.py). */
    static Map<String, Object> parseModelfile(String text) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String key : List.of("TEMPLATE", "SYSTEM")) {
            Matcher m = Pattern.compile("^" + key + "\\s+\"\"\"(.*?)\"\"\"", Pattern.DOTALL | Pattern.MULTILINE).matcher(text);
            if (!m.find()) m = Pattern.compile("^" + key + "\\s+\"(.*?)\"\\s*$", Pattern.MULTILINE).matcher(text);
            else m.reset();
            if (m.find()) out.put(key.toLowerCase(Locale.ROOT), m.group(1));
        }
        Map<String, Object> params = new LinkedHashMap<>();
        Matcher p = Pattern.compile("^PARAMETER\\s+(\\S+)\\s+(.+?)\\s*$", Pattern.MULTILINE).matcher(text);
        while (p.find()) {
            String k = p.group(1);
            String v = p.group(2).strip();
            if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) v = v.substring(1, v.length() - 1);
            if (k.equals("stop")) {
                @SuppressWarnings("unchecked")
                List<String> stops = (List<String>) params.computeIfAbsent("stop", x -> new ArrayList<String>());
                stops.add(v);
                continue;
            }
            params.put(k, number(v));
        }
        if (!params.isEmpty()) out.put("parameters", params);
        return out;
    }

    private static Object number(String v) {
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            try {
                return Double.parseDouble(v);
            } catch (NumberFormatException e2) {
                return v;
            }
        }
    }

    // ── downloads ───────────────────────────────────────────────────────────

    /** Waits between tries after a network failure: long enough for DNS to hand out another address. */
    static final int[] RETRY_SECONDS = {15, 30, 60, 60, 60};

    /**
     * A download that resumes where it stopped (HTTP Range), reporting bytes on {@code row},
     * retried after a network failure: a host that does not answer at one address often does
     * at the next one DNS gives out a minute later. Returns the whole file's SHA-256.
     */
    private String download(String url, Path to, String row, long expected) throws IOException, InterruptedException {
        for (int attempt = 0; ; attempt++) {
            try {
                return downloadOnce(url, to, row, expected);
            } catch (IOException e) {
                if (attempt >= RETRY_SECONDS.length) throw e;
                int wait = RETRY_SECONDS[attempt];
                log.info("[ai] {} from {} failed ({}); trying again in {} s", row, URI.create(url).getHost(), e.getMessage(), wait);
                set(row, "downloading", -1, -1, "Connection failed; trying again in " + wait + " s");
                Thread.sleep(wait * 1000L);
            }
        }
    }

    /** @param expected the size; -1 for a small file of unknown size, fetched whole, its progress not shown */
    private String downloadOnce(String url, Path to, String row, long expected) throws IOException, InterruptedException {
        MessageDigest sha = sha();
        boolean small = expected < 0;
        long have = Files.exists(to) ? Files.size(to) : 0;
        if (small || have > expected) {
            Files.deleteIfExists(to);
            have = 0;
        }
        if (have > 0) {
            // Resuming: the bar starts where the last download stopped, not at zero.
            if (!small) set(row, "downloading", have, expected, "resuming");
            try (InputStream in = Files.newInputStream(to)) {
                byte[] buf = new byte[1 << 20];
                int n;
                while ((n = in.read(buf)) > 0) sha.update(buf, 0, n);
            }
        }
        if (small || have < expected) {
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("User-Agent", UA);
            if (have > 0) headers.put("Range", "bytes=" + have + "-");
            Fetch.Response res = Fetch.get(URI.create(url), headers);
            if (res.status() != 200 && res.status() != 206) {
                res.close();
                throw new IOException("HTTP " + res.status() + " from " + URI.create(url).getHost());
            }
            boolean append = have > 0 && res.status() == 206;
            if (!append) {
                have = 0;
                sha = sha();
            }
            try (InputStream in = res.body();
                 OutputStream out = Files.newOutputStream(to, StandardOpenOption.CREATE,
                         append ? StandardOpenOption.APPEND : StandardOpenOption.TRUNCATE_EXISTING)) {
                byte[] buf = new byte[1 << 20];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    sha.update(buf, 0, n);
                    have += n;
                    if (!small) set(row, "downloading", have, expected, null);
                }
            }
        }
        if (!small) set(row, "downloading", have, expected, null);
        return HexFormat.of().formatHex(sha.digest());
    }

    // ── "Remove AI files" ───────────────────────────────────────────────────

    /** Deletes the private Ollama and its models; never the player's own. */
    public void removePrivate() throws IOException {
        if (working) throw new IllegalStateException("Set up AI is running; wait until it has finished.");
        if (ollama.state().source() == DesktopOllama.Source.PRIVATE) ollama.stop();
        DesktopOllama.endProcessesIn(ollama.privateDir());
        for (Path dir : List.of(ollama.privateDir(), ollama.privateModels(), ollama.dataDir().resolve("downloads"))) {
            deleteTreeRetrying(dir);
        }
        synchronized (rows) {
            rows.clear();
        }
        log.info("[ai] removed the private Ollama and its models");
        ollama.start();   // the player's own may still be there
    }

    private long removableBytes() {
        return size(ollama.privateDir()) + size(ollama.privateModels()) + size(ollama.dataDir() == null ? null
                : ollama.dataDir().resolve("downloads"));
    }

    private static long size(Path dir) {
        if (dir == null || !Files.exists(dir)) return 0;
        try (Stream<Path> files = Files.walk(dir)) {
            return files.filter(Files::isRegularFile).mapToLong(f -> {
                try {
                    return Files.size(f);
                } catch (IOException e) {
                    return 0;
                }
            }).sum();
        } catch (IOException e) {
            return 0;
        }
    }

    /** Windows lets go of a file a moment after the process that held it has ended: a few tries. */
    static void deleteTreeRetrying(Path dir) throws IOException {
        for (int i = 0; ; i++) {
            try {
                deleteTree(dir);
                return;
            } catch (IOException e) {
                if (i >= 10) throw e;
                try {
                    Thread.sleep(500);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    static void deleteTree(Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) return;
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path f : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(f);
        }
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private Map<String, String> wanted() {
        SetupStatusService s = setup.getIfAvailable();
        return s == null ? Map.of() : s.wantedModels();
    }

    /** Model names Ollama lists, normalised; empty when it does not answer. */
    Set<String> installedModels() {
        try {
            HttpResponse<String> r = local().send(HttpRequest.newBuilder(URI.create(base() + "/api/tags"))
                    .timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) return Set.of();
            Set<String> out = new java.util.HashSet<>();
            for (JsonNode m : json.readTree(r.body()).path("models")) out.add(normalise(m.path("name").asText()));
            return out;
        } catch (IOException e) {
            return Set.of();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Set.of();
        }
    }

    private String base() {
        return System.getProperty("praxis-chess.ollama.base-url", "http://127.0.0.1:" + DesktopOllama.PORT);
    }

    private static HttpClient local() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    }

    private void set(String name, String state, long completed, long total, String message) {
        synchronized (rows) {
            Model old = rows.get(name);
            String role = old == null ? (name.equals(OLLAMA_ROW) ? "Runs the AI models on this computer" : "") : old.role();
            long c = completed >= 0 ? completed : old == null ? 0 : old.completed();
            long t = total >= 0 ? total : old == null ? 0 : old.total();
            rows.put(name, new Model(name, role, state, c, t, message));
        }
    }

    private Path choiceFile() {
        return ollama.dataDir() == null ? null : ollama.dataDir().resolve("ai.json");
    }

    private long freeSpace() {
        try {
            Path d = ollama.dataDir();
            return d == null ? -1 : Files.getFileStore(d).getUsableSpace();
        } catch (IOException e) {
            return -1;
        }
    }

    static String normalise(String name) {
        return SetupStatusService.normalise(name);
    }

    private static long sum(Map<String, Long> m) {
        return m.values().stream().mapToLong(Long::longValue).sum();
    }

    private static String gb(long bytes) {
        return String.format(Locale.ROOT, "%.1f", bytes / 1e9);
    }

    private static MessageDigest sha() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
