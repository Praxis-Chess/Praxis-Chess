package com.praxis.service.backup;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * The desktop app's backups: what {@code docker/backup/backup.sh} does in the
 * Docker installs, in plain Java with PostgreSQL's own pg_dump and psql. No
 * Spring, so it also runs before the app starts (a restore needs the database
 * to itself).
 *
 * Writes the same files as the bash service, so {@link BackupService} reads
 * them unchanged and a snapshot moves between the Docker and desktop installs:
 * <pre>
 *   praxis-YYYYMMDD-HHMMSS.sql.gz   plain SQL (pg_dump --no-owner), gzip; UTC time
 *   praxis-….sql.gz.sha256          checksum, `sha256sum -c` format
 *   index.jsonl                     one line per snapshot, append-only
 *   verify.jsonl                    one line per test restore, append-only
 *   status.json                     the last check, rewritten each time
 * </pre>
 * The same promises too: nothing here ever deletes a snapshot; a data set that
 * did not change writes no file; a restore first saves the current data, loads
 * the snapshot beside the live database and compares every table's row count,
 * and only then swaps it in.
 */
public final class BackupEngine {

    private static final Logger log = LoggerFactory.getLogger(BackupEngine.class);

    /** praxis-20261222-093000.sql.gz */
    public static final Pattern NAME = Pattern.compile("praxis-\\d{8}-\\d{6}\\.sql\\.gz");
    private static final Pattern REASON = Pattern.compile("[a-z-]+");
    /** COPY public.games (…) FROM stdin; with quoted names read whole: public."Mixed Case". */
    private static final Pattern COPY = Pattern.compile("^COPY ((?:\"[^\"]+\"|[^\\s\".]+)(?:\\.(?:\"[^\"]+\"|[^\\s\".]+))?) .*FROM stdin;$");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    /** One operation at a time, as backup.sh's flock. */
    private static final ReentrantLock LOCK = new ReentrantLock();

    public static final int INTERVAL_HOURS = 24;
    public static final int VERIFY_DAYS = 7;

    /**
     * @param pgBin PostgreSQL's bin folder (pg_dump, psql); null to find them on the PATH
     */
    public record Config(Path dir, Path pgBin, String host, int port, String user, String password, String db,
                         String appVersion) {}

    /** @param file the new snapshot, or the newest one when nothing changed */
    public record SnapResult(boolean ok, String file, boolean unchanged, String error) {}

    /** @param undo the safety snapshot taken first: restoring it undoes this restore */
    public record RestoreResult(boolean ok, String file, String undo, String error) {}

    private final Config c;
    private final Path work;
    private final Path index;
    private final Path verifyLog;
    private final Path status;
    private final ObjectMapper json = new ObjectMapper();

    // the last check, kept in status.json
    private volatile long lastCheck;
    private volatile String lastResult;
    private volatile String lastError;
    private volatile String lastFile;

    public BackupEngine(Config c) {
        this.c = c;
        this.work = c.dir().resolve(".work");
        this.index = c.dir().resolve("index.jsonl");
        this.verifyLog = c.dir().resolve("verify.jsonl");
        this.status = c.dir().resolve("status.json");
        JsonNode s = readJson(status);
        if (s != null) {
            lastCheck = s.path("last_check_epoch").asLong(0);
            lastResult = text(s, "last_check_result");
            lastError = text(s, "last_error");
        }
        lastFile = lastIndexField("file");
    }

    /** The desktop app's settings, from the variables the window sets. Null outside the desktop app. */
    public static Config fromEnvironment(String appVersion) {
        String dir = System.getenv("PRAXIS_BACKUPS");
        String bin = System.getenv("PRAXIS_PG_BIN");
        if (dir == null || dir.isBlank() || bin == null || bin.isBlank()) return null;
        String port = System.getenv("PRAXIS_DB_PORT");
        return new Config(Path.of(dir), Path.of(bin), "127.0.0.1",
                port == null || port.isBlank() ? 5436 : Integer.parseInt(port.trim()),
                "praxis_chess_user", System.getenv("POSTGRES_PASSWORD"), "praxis_chess", appVersion);
    }

    public Path dir() {
        return c.dir();
    }

    // ── snapshot ────────────────────────────────────────────────────────────

    /** Takes a snapshot; nothing is written when the data has not changed since the newest one. */
    public SnapResult snapshot(String reason) {
        if (reason == null || !REASON.matcher(reason).matches()) {
            return new SnapResult(false, null, false, "reason must be lowercase words and dashes: " + reason);
        }
        LOCK.lock();
        try {
            return takeSnapshot(reason);
        } finally {
            LOCK.unlock();
        }
    }

    private SnapResult takeSnapshot(String reason) {
        Instant started = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        String name = "praxis-" + STAMP.format(started) + ".sql.gz";
        Path sql = work.resolve(name.replace(".gz", ""));
        Path gz = work.resolve(name);
        try {
            Files.createDirectories(work);
        } catch (IOException e) {
            return snapFailed("cannot write to " + c.dir());
        }
        try {
            if (Files.exists(c.dir().resolve(name))) {
                return snapFailed(name + " exists already; try again in a second");
            }
            Run r = run(List.of(tool("pg_dump"), "--no-owner", "--no-privileges", "-h", c.host(),
                    "-p", String.valueOf(c.port()), "-U", c.user(), "-d", c.db(), "-f", sql.toString()), null, 900);
            if (!r.ok()) return snapFailed("pg_dump failed: " + r.tail());

            String hash = contentHash(sql);
            String prev = lastIndexField("content_sha256");
            if (hash.equals(prev)) {
                Files.deleteIfExists(sql);
                lastFile = lastIndexField("file");
                log.info("[backup] no change since {}: nothing written ({})", lastFile, reason);
                return new SnapResult(true, lastFile, true, null);
            }

            Map<String, Long> rows;
            try (BufferedReader in = Files.newBufferedReader(sql, StandardCharsets.UTF_8)) {
                rows = dumpCounts(in);
            }
            try (InputStream in = Files.newInputStream(sql);
                 OutputStream out = new GZIPOutputStream(Files.newOutputStream(gz), 1 << 16)) {
                in.transferTo(out);
            } catch (IOException e) {
                Files.deleteIfExists(gz);
                return snapFailed("could not compress the snapshot (is the disk full?): " + e.getMessage());
            } finally {
                Files.deleteIfExists(sql);
            }
            if (!gzipReadable(gz)) {
                Files.deleteIfExists(gz);
                return snapFailed("the new snapshot could not be read back");
            }
            Path target = c.dir().resolve(name);
            Files.move(gz, target, StandardCopyOption.ATOMIC_MOVE);
            String sum = sha256(target);
            Files.writeString(c.dir().resolve(name + ".sha256"), sum + "  " + name + "\n");
            long bytes = Files.size(target);
            long seconds = Instant.now().getEpochSecond() - started.getEpochSecond();

            Map<String, Object> line = new LinkedHashMap<>();
            line.put("file", name);
            line.put("taken_at", started.toString());
            line.put("taken_epoch", started.getEpochSecond());
            line.put("reason", reason);
            line.put("bytes", bytes);
            line.put("sha256", sum);
            line.put("content_sha256", hash);
            line.put("rows", rows);
            line.put("seconds", seconds);
            line.put("pg_version", serverVersion());
            line.put("app_version", c.appVersion());
            append(index, line);
            lastFile = name;
            log.info("[backup] saved {} ({} bytes, {} s, {})", name, bytes, seconds, reason);
            return new SnapResult(true, name, false, null);
        } catch (IOException e) {
            quietDelete(sql);
            quietDelete(gz);
            return snapFailed("could not write the snapshot: " + e.getMessage());
        }
    }

    private static SnapResult snapFailed(String error) {
        log.warn("[backup] {}", error);
        return new SnapResult(false, null, false, error);
    }

    /** Records a scheduled or requested snapshot as the last check, as the bash service does. */
    public void recordCheck(SnapResult r) {
        lastCheck = Instant.now().getEpochSecond();
        if (r.ok()) {
            lastResult = r.unchanged() ? "unchanged" : "created";
            lastError = null;
        } else {
            lastResult = "error";
            lastError = r.error();
        }
        writeStatus();
    }

    public long lastCheckEpoch() {
        return lastCheck;
    }

    /** Snapshots in the folder but not in the index (copied in by hand) are indexed once, as "imported". */
    public void importUnindexed() {
        LOCK.lock();
        try (var files = Files.list(c.dir())) {
            List<String> known = indexedFiles();
            for (Path f : files.sorted().toList()) {
                String name = f.getFileName().toString();
                if (!NAME.matcher(name).matches() || known.contains(name)) continue;
                try {
                    indexImported(f);
                } catch (IOException e) {
                    log.warn("[backup] skipping unreadable {}: {}", name, e.getMessage());
                }
            }
        } catch (IOException e) {
            log.debug("[backup] cannot list {}: {}", c.dir(), e.getMessage());
        } finally {
            LOCK.unlock();
        }
    }

    private void indexImported(Path f) throws IOException {
        String name = f.getFileName().toString();
        if (!gzipReadable(f)) throw new IOException("not a readable gzip file");
        String sum = sha256(f);
        Path sha = f.resolveSibling(name + ".sha256");
        if (!Files.exists(sha)) Files.writeString(sha, sum + "  " + name + "\n");
        Files.createDirectories(work);
        Path sql = work.resolve("import.sql");
        try {
            try (InputStream in = new GZIPInputStream(Files.newInputStream(f), 1 << 16)) {
                Files.copy(in, sql, StandardCopyOption.REPLACE_EXISTING);
            }
            Map<String, Long> rows;
            try (BufferedReader in = Files.newBufferedReader(sql, StandardCharsets.UTF_8)) {
                rows = dumpCounts(in);
            }
            // The name says when it was taken (UTC); a copied file's own time says only when it was copied.
            long mtime = takenFromName(name);
            if (mtime == 0) mtime = Files.getLastModifiedTime(f).toInstant().getEpochSecond();
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("file", name);
            line.put("taken_at", Instant.ofEpochSecond(mtime).toString());
            line.put("taken_epoch", mtime);
            line.put("reason", "imported");
            line.put("bytes", Files.size(f));
            line.put("sha256", sum);
            line.put("content_sha256", contentHash(sql));
            line.put("rows", rows);
            line.put("seconds", null);
            line.put("pg_version", null);
            line.put("app_version", null);
            append(index, line);
            log.info("[backup] indexed existing {}", name);
        } finally {
            Files.deleteIfExists(sql);
        }
    }

    /** praxis-20261222-093000.sql.gz → that moment in UTC, as epoch seconds; 0 when the name says nothing. */
    static long takenFromName(String name) {
        if (!NAME.matcher(name).matches()) return 0;
        try {
            return java.time.LocalDateTime.parse(name.substring(7, 22), DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
                    .toEpochSecond(ZoneOffset.UTC);
        } catch (java.time.DateTimeException e) {
            return 0;
        }
    }

    // ── checks ──────────────────────────────────────────────────────────────

    /** A snapshot by name, inside the backup folder only; null when there is no such file. */
    public Path resolve(String name) {
        if (name == null || !NAME.matcher(name).matches()) return null;
        Path f = c.dir().resolve(name);
        return Files.isRegularFile(f) ? f : null;
    }

    /** Checksum (when there is one) and a full read of the gzip stream. Null when fine, else the problem. */
    public String checkFile(Path f) {
        try {
            Path sha = f.resolveSibling(f.getFileName() + ".sha256");
            if (Files.exists(sha)) {
                String want = Files.readString(sha).trim().split("\\s+")[0];
                if (!want.equalsIgnoreCase(sha256(f))) return "checksum mismatch";
            }
            return gzipReadable(f) ? null : "the file is damaged (gzip test failed)";
        } catch (IOException e) {
            return "cannot read the file: " + e.getMessage();
        }
    }

    /** Rows per table in a snapshot. Empty when the file holds no data blocks (not a Praxis dump). */
    public Map<String, Long> snapshotCounts(Path f) throws IOException {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(
                new GZIPInputStream(Files.newInputStream(f), 1 << 16), StandardCharsets.UTF_8))) {
            return dumpCounts(in);
        }
    }

    // ── verify ──────────────────────────────────────────────────────────────

    /** Test restore into a scratch database; appends one line to verify.jsonl. Null name: the newest snapshot. */
    public boolean verify(String name) {
        LOCK.lock();
        try {
            String file = name != null ? name : lastIndexField("file");
            if (file == null) {
                log.info("[backup] no snapshot to verify yet");
                return false;
            }
            long started = Instant.now().getEpochSecond();
            String error = null;
            int tables = 0;
            long total = 0;
            Path f = resolve(file);
            if (f == null) {
                error = "file not found: " + file;
            } else {
                log.info("[backup] verifying {} in a scratch database", file);
                error = checkFile(f);
                Map<String, Long> want = Map.of();
                if (error == null) {
                    try {
                        want = snapshotCounts(f);
                    } catch (IOException e) {
                        error = "cannot read the file: " + e.getMessage();
                    }
                    tables = want.size();
                    total = want.values().stream().mapToLong(Long::longValue).sum();
                }
                if (error == null) error = loadInto(f, "praxis_verify");
                if (error == null) error = compareCounts(want, "praxis_verify");
                admin("drop database if exists praxis_verify");
            }
            Map<String, Object> line = new LinkedHashMap<>();
            long now = Instant.now().getEpochSecond();
            line.put("file", file);
            line.put("verified_at", Instant.ofEpochSecond(now).toString());
            line.put("verified_epoch", now);
            line.put("ok", error == null);
            line.put("tables", tables);
            line.put("rows", total);
            line.put("seconds", now - started);
            line.put("error", error);
            try {
                append(verifyLog, line);
            } catch (IOException e) {
                log.warn("[backup] cannot write verify.jsonl: {}", e.getMessage());
            }
            if (error == null) log.info("[backup] verified {}: {} tables, {} rows", file, tables, total);
            else log.warn("[backup] VERIFICATION FAILED for {}: {}", file, error);
            writeStatus();
            return error == null;
        } finally {
            LOCK.unlock();
        }
    }

    /** Epoch of the last successful test restore, 0 when none. */
    public long lastVerifiedOk() {
        long last = 0;
        for (JsonNode v : lines(verifyLog)) {
            if (v.path("ok").asBoolean(false)) last = Math.max(last, v.path("verified_epoch").asLong(0));
        }
        return last;
    }

    // ── restore ─────────────────────────────────────────────────────────────

    /**
     * Replaces the live database with a snapshot. Only while nothing else is
     * connected to it: the desktop app runs this before Spring starts.
     */
    public RestoreResult restore(String name) {
        LOCK.lock();
        try {
            Path f = resolve(name);
            if (f == null) return restoreFailed(name, null, "no such snapshot: " + name);
            String problem = checkFile(f);
            if (problem != null) return restoreFailed(name, null, name + ": " + problem);
            long others = otherConnections();
            if (others != 0) {
                return restoreFailed(name, null, others < 0 ? "the database does not answer"
                        : "the app is still connected to the database (" + others + " connections)");
            }

            log.info("[backup] restore 1/4: safety snapshot of the current data");
            SnapResult safety = takeSnapshot("before-restore");
            if (!safety.ok()) return restoreFailed(name, null, "safety snapshot failed, nothing was changed: " + safety.error());
            String undo = safety.file();

            log.info("[backup] restore 2/4: loading {} into praxis_incoming", name);
            Map<String, Long> want = snapshotCounts(f);
            String err = loadInto(f, "praxis_incoming");
            if (err == null) err = compareCounts(want, "praxis_incoming");
            if (err != null) {
                admin("drop database if exists praxis_incoming");
                return restoreFailed(name, undo, "the snapshot did not load, your data is untouched: " + err);
            }

            log.info("[backup] restore 3/4: swapping it in");
            if (otherConnections() != 0) {
                admin("drop database if exists praxis_incoming");
                return restoreFailed(name, undo, "something connected meanwhile; your data is untouched");
            }
            String drop = admin("drop database \"" + c.db() + "\"");
            if (drop != null) {
                admin("drop database if exists praxis_incoming");
                return restoreFailed(name, undo, "could not replace the database, your data is untouched: " + drop);
            }
            String rename = admin("alter database praxis_incoming rename to \"" + c.db() + "\"");
            if (rename != null) {
                // The live database is gone and the snapshot sits in praxis_incoming: say exactly how to finish.
                return restoreFailed(name, undo, "rename failed; the restored data is in praxis_incoming: " + rename);
            }
            log.info("[backup] restore 4/4: restored {}; to undo, restore {}", name, undo);
            return new RestoreResult(true, name, undo, null);
        } catch (IOException e) {
            return restoreFailed(name, null, "cannot read the snapshot: " + e.getMessage());
        } finally {
            LOCK.unlock();
        }
    }

    private static RestoreResult restoreFailed(String file, String undo, String error) {
        log.warn("[backup] restore of {} failed: {}", file, error);
        return new RestoreResult(false, file, undo, error);
    }

    /** Connections to the live database other than ours; -1 when the server does not answer. */
    private long otherConnections() {
        Run r = psql("postgres", "select count(*) from pg_stat_activity where datname = '" + c.db()
                + "' and pid <> pg_backend_pid()");
        if (!r.ok()) return -1;
        try {
            return Long.parseLong(r.out().trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Drops and creates {@code db}, then loads the snapshot into it. Null when it worked, else the error. */
    private String loadInto(Path f, String db) {
        String err = admin("drop database if exists \"" + db + "\"");
        if (err == null) err = admin("create database \"" + db + "\"");
        if (err != null) return err;
        Path errFile = work.resolve("load.err");
        try {
            Files.createDirectories(work);
            ProcessBuilder pb = new ProcessBuilder(tool("psql"), "-X", "-q", "-v", "ON_ERROR_STOP=1", "-h", c.host(),
                    "-p", String.valueOf(c.port()), "-U", c.user(), "-d", db)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(errFile.toFile());
            env(pb);
            Process p = pb.start();
            try (InputStream in = new GZIPInputStream(Files.newInputStream(f), 1 << 16);
                 OutputStream out = p.getOutputStream()) {
                in.transferTo(out);
            } catch (IOException e) {
                // psql stopped reading: ON_ERROR_STOP; its exit code and stderr say why
            }
            if (!p.waitFor(3600, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return "loading took over an hour";
            }
            if (p.exitValue() != 0) return tail(Files.readString(errFile, StandardCharsets.UTF_8));
            return null;
        } catch (IOException e) {
            return "psql: " + e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "interrupted";
        }
    }

    /** Do the loaded tables hold exactly the rows the dump holds? Null when they do, else the differences. */
    private String compareCounts(Map<String, Long> want, String db) {
        Map<String, Long> got = dbCounts(db);
        if (got == null) return "could not count the rows";
        List<String> diff = new ArrayList<>();
        for (var e : want.entrySet()) {
            Long g = got.get(e.getKey());
            if (!e.getValue().equals(g)) diff.add(e.getKey() + ": " + e.getValue() + " became " + (g == null ? "missing" : g));
        }
        return diff.isEmpty() ? null : "row counts differ: " + String.join("; ", diff.subList(0, Math.min(6, diff.size())));
    }

    /** Rows per table in a database, in one query. Null when it cannot be read. */
    public Map<String, Long> dbCounts(String db) {
        Run r = psql(db, "select table_name, (xpath('/row/c/text()', query_to_xml(format('select count(*) as c from public.%I', "
                + "table_name), false, true, '')))[1]::text from information_schema.tables "
                + "where table_schema = 'public' and table_type = 'BASE TABLE' order by 1");
        if (!r.ok()) return null;
        Map<String, Long> out = new TreeMap<>();
        for (String line : r.out().split("\\R")) {
            int bar = line.indexOf('|');
            if (bar > 0) out.put(line.substring(0, bar), Long.parseLong(line.substring(bar + 1).trim()));
        }
        return out;
    }

    /** True when the live database has at least one table: there is something worth saving. */
    public boolean hasData() {
        Map<String, Long> counts = dbCounts(c.db());
        return counts != null && !counts.isEmpty();
    }

    // ── status.json ─────────────────────────────────────────────────────────

    /** Rewritten after each check and as a heartbeat: the app reads "updated_epoch" as "the service runs". */
    public void writeStatus() {
        long now = Instant.now().getEpochSecond();
        JsonNode lastVerify = lines(verifyLog).stream().reduce((a, b) -> b).orElse(null);
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("service", "running");
        s.put("updated_at", Instant.ofEpochSecond(now).toString());
        s.put("updated_epoch", now);
        s.put("last_check_at", lastCheck > 0 ? Instant.ofEpochSecond(lastCheck).toString() : null);
        s.put("last_check_epoch", lastCheck);
        s.put("last_check_result", lastResult);
        s.put("last_error", lastError);
        s.put("last_snapshot", lastFile);
        s.put("last_verify_at", lastVerify == null ? null : text(lastVerify, "verified_at"));
        s.put("last_verify_ok", lastVerify == null ? null : lastVerify.path("ok").asBoolean(false));
        s.put("last_verify_error", lastVerify == null ? null : text(lastVerify, "error"));
        s.put("interval_hours", INTERVAL_HOURS);
        s.put("verify_days", VERIFY_DAYS);
        try {
            Files.createDirectories(c.dir());
            Path tmp = c.dir().resolve("status.json.tmp");
            Files.writeString(tmp, json.writeValueAsString(s) + "\n");
            Files.move(tmp, status, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            log.warn("[backup] cannot write status.json: {}", e.getMessage());
        }
    }

    /** Half-written leftovers of a cut-off run, never snapshots (those are moved out of .work when complete). */
    public void clearWork() {
        try (var files = Files.list(work)) {
            for (Path f : files.toList()) {
                String n = f.getFileName().toString();
                if (n.endsWith(".sql") || n.endsWith(".sql.gz") || n.endsWith(".upload")) Files.deleteIfExists(f);
            }
        } catch (IOException ignored) {
            // no .work yet
        }
    }

    // ── the dump's own content ──────────────────────────────────────────────

    /**
     * The dump minus what differs between two dumps of the same data: header
     * comments (versions, times) and PostgreSQL 17.6+'s random \restrict key.
     * Same rule as backup.sh's content_hash, line endings ignored.
     */
    static String contentHash(Path sql) throws IOException {
        MessageDigest md = sha();
        try (BufferedReader in = Files.newBufferedReader(sql, StandardCharsets.UTF_8)) {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.startsWith("--") || line.startsWith("\\restrict") || line.startsWith("\\unrestrict")) continue;
                md.update(line.getBytes(StandardCharsets.UTF_8));
                md.update((byte) '\n');
            }
        }
        return HexFormat.of().formatHex(md.digest());
    }

    /**
     * Rows per table in a plain-SQL dump: the lines between each
     * "COPY … FROM stdin;" and its "\." terminator. COPY escapes newlines inside
     * values, so one line is one row.
     */
    static Map<String, Long> dumpCounts(BufferedReader in) throws IOException {
        Map<String, Long> out = new TreeMap<>();
        String table = null;
        long n = 0;
        String line;
        while ((line = in.readLine()) != null) {
            if (table == null) {
                var m = COPY.matcher(line);
                if (m.matches()) {
                    table = m.group(1).replaceFirst("^public\\.", "").replace("\"", "");
                    n = 0;
                }
            } else if (line.equals("\\.")) {
                out.put(table, n);
                table = null;
            } else {
                n++;
            }
        }
        return out;
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private record Run(boolean ok, String out, String err) {
        String tail() {
            return BackupEngine.tail(err.isBlank() ? out : err);
        }
    }

    private static String tail(String text) {
        String[] lines = text.strip().split("\\R");
        int from = Math.max(0, lines.length - 2);
        return String.join(" ", List.of(lines).subList(from, lines.length)).strip();
    }

    private String tool(String name) {
        String exe = System.getProperty("os.name", "").startsWith("Windows") ? name + ".exe" : name;
        return c.pgBin() == null ? exe : c.pgBin().resolve(exe).toString();
    }

    private void env(ProcessBuilder pb) {
        Map<String, String> e = pb.environment();
        e.keySet().removeIf(k -> k.toUpperCase(java.util.Locale.ROOT).startsWith("PG"));
        if (c.password() != null) e.put("PGPASSWORD", c.password());
    }

    private Run run(List<String> cmd, String stdin, int seconds) {
        try {
            Files.createDirectories(work);
            Path out = Files.createTempFile(work, "out", ".txt");
            Path err = Files.createTempFile(work, "err", ".txt");
            try {
                ProcessBuilder pb = new ProcessBuilder(cmd).redirectOutput(out.toFile()).redirectError(err.toFile());
                env(pb);
                if (stdin == null) pb.redirectInput(ProcessBuilder.Redirect.from(nullDevice()));
                Process p = pb.start();
                if (stdin != null) {
                    try (OutputStream o = p.getOutputStream()) {
                        o.write(stdin.getBytes(StandardCharsets.UTF_8));
                    }
                }
                if (!p.waitFor(seconds, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                    return new Run(false, "", "took over " + seconds + " s");
                }
                return new Run(p.exitValue() == 0, Files.readString(out, StandardCharsets.UTF_8),
                        Files.readString(err, StandardCharsets.UTF_8));
            } finally {
                Files.deleteIfExists(out);
                Files.deleteIfExists(err);
            }
        } catch (IOException e) {
            return new Run(false, "", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Run(false, "", "interrupted");
        }
    }

    private static java.io.File nullDevice() {
        return new java.io.File(System.getProperty("os.name", "").startsWith("Windows") ? "NUL" : "/dev/null");
    }

    private Run psql(String db, String sql) {
        return run(List.of(tool("psql"), "-X", "-q", "-At", "-v", "ON_ERROR_STOP=1", "-h", c.host(),
                "-p", String.valueOf(c.port()), "-U", c.user(), "-d", db, "-c", sql), null, 120);
    }

    /** psql on the maintenance database, for CREATE/DROP DATABASE. Null when it worked, else the error. */
    private String admin(String sql) {
        Run r = psql("postgres", sql);
        return r.ok() ? null : r.tail();
    }

    private String serverVersion() {
        Run r = psql("postgres", "show server_version");
        return r.ok() ? r.out().strip() : null;
    }

    private static boolean gzipReadable(Path f) {
        try (InputStream in = new GZIPInputStream(Files.newInputStream(f), 1 << 16)) {
            in.transferTo(OutputStream.nullOutputStream());
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    static String sha256(Path f) throws IOException {
        MessageDigest md = sha();
        try (InputStream in = Files.newInputStream(f)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        return HexFormat.of().formatHex(md.digest());
    }

    private static MessageDigest sha() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void append(Path file, Map<String, Object> line) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, json.writeValueAsString(line) + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    private List<JsonNode> lines(Path f) {
        List<JsonNode> out = new ArrayList<>();
        if (!Files.isReadable(f)) return out;
        try {
            for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                if (line.isBlank()) continue;
                try {
                    out.add(json.readTree(line));
                } catch (IOException e) {
                    log.debug("[backup] skipping a bad line in {}", f.getFileName());
                }
            }
        } catch (IOException e) {
            log.debug("[backup] {} unreadable: {}", f, e.getMessage());
        }
        return out;
    }

    private List<String> indexedFiles() {
        return lines(index).stream().map(n -> text(n, "file")).filter(java.util.Objects::nonNull).toList();
    }

    private String lastIndexField(String field) {
        List<JsonNode> all = lines(index);
        return all.isEmpty() ? null : text(all.getLast(), field);
    }

    private JsonNode readJson(Path f) {
        try {
            return Files.isReadable(f) ? json.readTree(Files.readString(f)) : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static String text(JsonNode n, String field) {
        if (n == null || !n.hasNonNull(field)) return null;
        String s = n.path(field).asText("");
        return s.isBlank() ? null : s;
    }

    private static void quietDelete(Path f) {
        try {
            Files.deleteIfExists(f);
        } catch (IOException ignored) {
            // a leftover in .work, cleared at the next start
        }
    }
}
