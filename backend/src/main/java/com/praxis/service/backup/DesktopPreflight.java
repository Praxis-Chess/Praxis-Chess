package com.praxis.service.backup;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.FileAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What the desktop app does before Spring starts, while nothing else is
 * connected to the database:
 * <ol>
 *   <li>a restore the player asked for (Settings → Backups): the app wrote the
 *       request and exited with {@link #RESTART}, and the window started it again;</li>
 *   <li>otherwise, when this is a different build than last time, a snapshot
 *       first: schema changes made by a new version cannot be rolled back.</li>
 * </ol>
 * Does nothing outside the desktop app (the window sets PRAXIS_PG_BIN).
 */
public final class DesktopPreflight {

    private static final Logger log = LoggerFactory.getLogger(DesktopPreflight.class);

    /** Exit code that asks the window to start the app again (to finish a restore). */
    public static final int RESTART = 75;

    private static final ObjectMapper JSON = new ObjectMapper();

    private DesktopPreflight() {}

    static Path requestFile(Path dir) {
        return dir.resolve(".restore").resolve("request.json");
    }

    static Path resultFile(Path dir) {
        return dir.resolve(".restore").resolve("result.json");
    }

    /**
     * @param appVersion the app version, recorded with each snapshot
     * @param build      this build: the version and the JAR's size and time, so a newer build counts as new even
     *                   when the version number stayed the same. A snapshot of data that did not change writes no
     *                   file, so a reinstall of the same build costs nothing.
     */
    public static void run(String appVersion, String build) {
        BackupEngine.Config config = BackupEngine.fromEnvironment(appVersion);
        if (config == null) return;
        logToFile();
        try {
            Files.createDirectories(config.dir());
            BackupEngine engine = new BackupEngine(config);
            engine.clearWork();
            engine.importUnindexed();

            Path request = requestFile(config.dir());
            if (Files.exists(request)) {
                restoreRequested(engine, request);
            } else {
                snapshotIfNewBuild(engine, build);
            }
            remember(config.dir(), build);
        } catch (Exception e) {
            // Never stops the app from starting: the Backups card shows what went wrong.
            log.error("[backup] before start: {}", e.getMessage(), e);
        }
    }

    private static void restoreRequested(BackupEngine engine, Path request) throws IOException {
        JsonNode r = JSON.readTree(Files.readString(request));
        String file = r.path("file").asText(null);
        // Removed first: a restore that ends the process must not run again at every start.
        Files.delete(request);
        log.info("[backup] restoring {} as asked in Settings", file);
        BackupEngine.RestoreResult result = engine.restore(file);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", result.ok());
        out.put("file", result.file());
        out.put("undo", result.undo());
        out.put("error", result.error());
        out.put("at_epoch", Instant.now().getEpochSecond());
        Path target = resultFile(engine.dir());
        Path tmp = target.resolveSibling("result.json.tmp");
        Files.writeString(tmp, JSON.writeValueAsString(out) + "\n");
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        engine.writeStatus();
    }

    private static void snapshotIfNewBuild(BackupEngine engine, String build) {
        if (build == null) return;
        String last = readQuietly(engine.dir().resolve(".app-build"));
        if (build.equals(last) || !engine.hasData()) return;
        log.info("[backup] a new build of Praxis ({} → {}): saving the data first", last, build);
        BackupEngine.SnapResult r = engine.snapshot("before-update");
        engine.recordCheck(r);
    }

    private static void remember(Path dir, String build) throws IOException {
        if (build != null) Files.writeString(dir.resolve(".app-build"), build + "\n");
    }

    private static String readQuietly(Path f) {
        try {
            return Files.exists(f) ? Files.readString(f).strip() : null;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Spring sets up logging only once it starts; until then this step writes to
     * logs/before-start.log, so a restore leaves a trace. Spring replaces this setup.
     */
    private static void logToFile() {
        String logs = System.getenv("PRAXIS_LOGS");
        if (logs == null || logs.isBlank() || !(LoggerFactory.getILoggerFactory() instanceof LoggerContext ctx)) return;
        PatternLayoutEncoder encoder = new PatternLayoutEncoder();
        encoder.setContext(ctx);
        encoder.setPattern("%d{yyyy-MM-dd'T'HH:mm:ss.SSSXXX} %-5level %logger{0} %msg%n");
        encoder.start();
        FileAppender<ILoggingEvent> file = new FileAppender<>();
        file.setContext(ctx);
        file.setFile(Path.of(logs, "before-start.log").toString());
        file.setAppend(true);
        file.setEncoder(encoder);
        file.start();
        ch.qos.logback.classic.Logger root = ctx.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        root.detachAndStopAllAppenders();
        root.addAppender(file);
        root.setLevel(ch.qos.logback.classic.Level.INFO);
    }
}
