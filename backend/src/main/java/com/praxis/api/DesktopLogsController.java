package com.praxis.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** The desktop app's logs: what this install is, at the top of every run, and the folder itself in Explorer. */
@RestController
@RequestMapping("/api/setup/logs")
@ConditionalOnProperty(prefix = "praxis-chess", name = "install", havingValue = "desktop")
public class DesktopLogsController {

    private static final Logger log = LoggerFactory.getLogger(DesktopLogsController.class);

    /** Shows a folder to the player; a seam for tests. */
    interface Opener {
        void open(Path folder) throws IOException;
    }

    private final Path logs;
    private final Opener opener;

    @Autowired
    public DesktopLogsController() {
        this(folder(System.getenv("PRAXIS_LOGS")), DesktopLogsController::explorer);
    }

    DesktopLogsController(Path logs, Opener opener) {
        this.logs = logs;
        this.opener = opener;
    }

    @EventListener(ApplicationReadyEvent.class)
    void whatThisIs() {
        Runtime r = Runtime.getRuntime();
        log.info("[start] Praxis Chess {} on {} {}, Java {}, {} processors, up to {} MB of memory",
                System.getenv().getOrDefault("PRAXIS_VERSION", "(development)"), System.getProperty("os.name"),
                System.getProperty("os.version"), System.getProperty("java.version"), r.availableProcessors(),
                r.maxMemory() / (1024 * 1024));
    }

    /** Opens the logs folder, and only that one: the request names no path. */
    @PostMapping("/open")
    public ResponseEntity<Map<String, Object>> open() {
        if (logs == null || !Files.isDirectory(logs)) {
            return ResponseEntity.status(404).body(Map.of("error", "The logs folder was not found"));
        }
        try {
            opener.open(logs);
            return ResponseEntity.ok(Map.of("opened", true));
        } catch (IOException e) {
            log.warn("[logs] could not open {}: {}", logs, e.getMessage());
            return ResponseEntity.internalServerError().body(Map.of("error", "Windows could not open the folder: " + logs));
        }
    }

    private static Path folder(String dir) {
        return dir == null || dir.isBlank() ? null : Path.of(dir);
    }

    private static void explorer(Path folder) throws IOException {
        String windows = System.getenv("SystemRoot");
        Path exe = Path.of(windows == null || windows.isBlank() ? "C:\\Windows" : windows, "explorer.exe");
        new ProcessBuilder(exe.toString(), folder.toAbsolutePath().toString()).start();
    }
}
