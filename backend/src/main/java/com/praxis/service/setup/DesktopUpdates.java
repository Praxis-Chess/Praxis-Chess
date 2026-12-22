package com.praxis.service.setup;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Settings → Updates in the desktop app: is there a newer Praxis Chess than this one?
 *
 * <p>Asks GitHub for the project's releases at most once a day, and only while
 * Settings is open. The request carries no data about the player: it is a plain
 * read of the public releases list. A release counts when it is published (not a
 * draft or a pre-release) and has the Windows installer attached. Nothing is
 * downloaded or installed: the card links to the release page.
 *
 * <p>"Check for new versions" can be turned off; the choice is kept in
 * {@code updates.json} in the data folder.
 */
@Service
@ConditionalOnProperty(prefix = "praxis-chess", name = "install", havingValue = "desktop")
public class DesktopUpdates {

    private static final Logger log = LoggerFactory.getLogger(DesktopUpdates.class);

    static final URI RELEASES = URI.create("https://api.github.com/repos/Praxis-Chess/Praxis-Chess/releases?per_page=30");
    static final String PAGE_PREFIX = "https://github.com/Praxis-Chess/Praxis-Chess/releases/";
    static final Duration EVERY = Duration.ofHours(24);
    /** After a failed check, try again sooner than a day. */
    static final Duration RETRY = Duration.ofHours(1);
    private static final Pattern INSTALLER = Pattern.compile("Praxis-Chess-\\d+\\.\\d+\\.\\d+-setup\\.exe");
    private static final Pattern VERSION = Pattern.compile("v?(\\d+)\\.(\\d+)\\.(\\d+)");
    private static final int MAX_BODY = 4 * 1024 * 1024;

    /** The newest release with an installer. */
    public record Release(String version, String url, String published) {}

    /**
     * @param current  this install's version, null when unknown (a development build)
     * @param check    "Check for new versions" is on
     * @param checking a check is under way
     * @param latest   the newest release with an installer, null before the first check or when there is none
     * @param newer    latest is newer than current
     * @param error    why the last check failed, null when it worked
     */
    public record Status(String current, boolean check, boolean checking, Instant checkedAt,
                         Release latest, boolean newer, String error) {}

    /** Reads the releases list; a seam for tests. */
    interface Source {
        String releases() throws IOException;
    }

    private final ObjectMapper json = new ObjectMapper();
    private final Path data;
    private final String current;
    private final Source source;
    private final Clock clock;

    private volatile boolean checking;
    private volatile Instant checkedAt;
    private volatile Release latest;
    private volatile String error;

    @Autowired
    public DesktopUpdates() {
        this(dataDir(), System.getenv("PRAXIS_VERSION"), DesktopUpdates::fetch, Clock.systemUTC());
    }

    DesktopUpdates(Path data, String current, Source source, Clock clock) {
        this.data = data;
        this.current = current == null || !VERSION.matcher(current.trim()).matches() ? null : current.trim();
        this.source = source;
        this.clock = clock;
    }

    /** What the card shows. Starts a check in the background when one is due. */
    public Status status() {
        if (enabled() && due()) checkInBackground();
        return snapshot();
    }

    /** "Check now". */
    public Status checkNow() {
        checkInBackground();
        return snapshot();
    }

    public Status setEnabled(boolean on) {
        Path f = choiceFile();
        if (f != null) {
            try {
                if (on) Files.deleteIfExists(f);
                else Files.writeString(f, "{\"check\":false}\n");
            } catch (IOException e) {
                log.warn("[updates] cannot save the choice: {}", e.getMessage());
            }
        }
        return status();
    }

    public boolean enabled() {
        Path f = choiceFile();
        try {
            if (f != null && Files.exists(f)) return json.readTree(Files.readString(f)).path("check").asBoolean(true);
        } catch (IOException e) {
            log.debug("[updates] {} unreadable: {}", f, e.getMessage());
        }
        return true;
    }

    private boolean due() {
        Instant at = checkedAt;
        if (at == null) return true;
        return at.plus(error == null ? EVERY : RETRY).isBefore(clock.instant());
    }

    private Status snapshot() {
        Release l = latest;
        boolean newer = l != null && current != null && compare(l.version(), current) > 0;
        return new Status(current, enabled(), checking, checkedAt, l, newer, error);
    }

    private synchronized void checkInBackground() {
        if (checking) return;
        checking = true;
        Thread t = new Thread(() -> {
            try {
                checkOnce();
            } finally {
                checking = false;
            }
        }, "praxis-update-check");
        t.setDaemon(true);
        t.start();
    }

    /** One check, on the calling thread. */
    void checkOnce() {
        try {
            latest = newest(source.releases());
            error = null;
        } catch (IOException | RuntimeException e) {
            error = "GitHub could not be reached (" + e.getMessage() + ")";
            log.info("[updates] check failed: {}", e.getMessage());
        } finally {
            checkedAt = clock.instant();
        }
    }

    /** The newest published release that has the installer, from GitHub's releases list. */
    Release newest(String body) throws IOException {
        JsonNode list = json.readTree(body);
        if (!list.isArray()) throw new IOException("unexpected answer");
        Release best = null;
        for (JsonNode r : list) {
            if (r.path("draft").asBoolean(false) || r.path("prerelease").asBoolean(false)) continue;
            String tag = r.path("tag_name").asText("");
            if (!VERSION.matcher(tag).matches()) continue;
            String page = r.path("html_url").asText("");
            if (!page.startsWith(PAGE_PREFIX)) continue;
            boolean installer = false;
            for (JsonNode a : r.path("assets")) installer |= INSTALLER.matcher(a.path("name").asText("")).matches();
            if (!installer) continue;
            String v = tag.startsWith("v") ? tag.substring(1) : tag;
            if (best == null || compare(v, best.version()) > 0) {
                String published = r.path("published_at").asText(null);
                best = new Release(v, page, published);
            }
        }
        return best;
    }

    /** Compares two "1.6.0" versions by their numbers. */
    static int compare(String a, String b) {
        var ma = VERSION.matcher(a);
        var mb = VERSION.matcher(b);
        if (!ma.matches() || !mb.matches()) throw new IllegalArgumentException(a + " / " + b);
        for (int i = 1; i <= 3; i++) {
            int c = Long.compare(Long.parseLong(ma.group(i)), Long.parseLong(mb.group(i)));
            if (c != 0) return c;
        }
        return 0;
    }

    private Path choiceFile() {
        return data == null ? null : data.resolve("updates.json");
    }

    private static Path dataDir() {
        String d = System.getenv("PRAXIS_DATA");
        return d == null || d.isBlank() ? null : Path.of(d);
    }

    private static String fetch() throws IOException {
        Map<String, String> headers = Map.of(
                "User-Agent", "praxis-chess-desktop",
                "X-GitHub-Api-Version", "2022-11-28");
        try (Fetch.Response r = Fetch.get(RELEASES, headers)) {
            if (r.status() != 200) throw new IOException("GitHub answered " + r.status());
            InputStream in = r.body();
            byte[] body = in.readNBytes(MAX_BODY + 1);
            if (body.length > MAX_BODY) throw new IOException("answer too large");
            return new String(body, java.nio.charset.StandardCharsets.UTF_8);
        }
    }
}
