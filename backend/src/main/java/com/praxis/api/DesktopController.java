package com.praxis.api;

import com.praxis.pipeline.AnalysisProgressTracker;
import com.praxis.play.PracticeAnalysisProgress;
import com.praxis.service.chesscom.SyncService;
import com.praxis.service.diagnosis.LibraryDiagnosisJob;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationContext;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * What the desktop app's window asks the app it started. Exists only in the
 * desktop app ({@code praxis-chess.install: desktop}).
 *
 * Every call carries the token the window generated at launch, in
 * {@code X-Praxis-Token}: only the window that started this app can stop it.
 */
@RestController
@RequestMapping("/api/desktop")
@ConditionalOnProperty(prefix = "praxis-chess", name = "install", havingValue = "desktop")
public class DesktopController {

    private static final Logger log = LoggerFactory.getLogger(DesktopController.class);

    public record Hello(String app, String version, String instance) {}

    /** @param work what is running, in words for the close dialog: "Analysing games, 12 of 40" */
    public record Busy(boolean busy, List<String> work) {}

    private final byte[] token;
    private final String instance;
    private final AnalysisProgressTracker analysis;
    private final LibraryDiagnosisJob commentary;
    private final SyncService sync;
    private final PracticeAnalysisProgress practice;
    private final ApplicationContext context;

    public DesktopController(@Value("${praxis-chess.desktop.token:}") String token,
                             @Value("${praxis-chess.desktop.instance:}") String instance,
                             AnalysisProgressTracker analysis, LibraryDiagnosisJob commentary, SyncService sync,
                             PracticeAnalysisProgress practice, ApplicationContext context) {
        this.token = token.getBytes(StandardCharsets.UTF_8);
        this.instance = instance;
        this.analysis = analysis;
        this.commentary = commentary;
        this.sync = sync;
        this.practice = practice;
        this.context = context;
        if (token.isBlank()) log.warn("[desktop] no launch token: the desktop endpoints refuse every call");
    }

    /** The window checks the instance it generated comes back: it never attaches to another Praxis. */
    @GetMapping("/hello")
    public ResponseEntity<Hello> hello(@RequestHeader(value = "X-Praxis-Token", required = false) String t) {
        if (!allowed(t)) return ResponseEntity.status(403).build();
        String version = DesktopController.class.getPackage().getImplementationVersion();
        return ResponseEntity.ok(new Hello("praxis-chess", version, instance));
    }

    /** Asked when the window is closed: with work running, the player chooses between the tray and stopping. */
    @GetMapping("/busy")
    public ResponseEntity<Busy> busy(@RequestHeader(value = "X-Praxis-Token", required = false) String t) {
        if (!allowed(t)) return ResponseEntity.status(403).build();
        List<String> work = new ArrayList<>();
        if (analysis.isRunning()) {
            work.add(analysis.getTotal() > 0
                    ? "Analysing games, " + analysis.getCompleted() + " of " + analysis.getTotal()
                    : "Analysing games");
        } else if (analysis.isQueued()) {
            work.add("Games waiting for analysis");
        }
        if (analysis.isPatternGenerating()) work.add("Updating the pattern report");
        LibraryDiagnosisJob.State c = commentary.state();
        if (c == LibraryDiagnosisJob.State.RUNNING || c == LibraryDiagnosisJob.State.QUEUED) {
            work.add("Writing commentary on your mistakes");
        }
        if (sync.busy()) work.add("Syncing games from Chess.com");
        if (practice.active()) work.add("Analysing a practice game");
        return ResponseEntity.ok(new Busy(!work.isEmpty(), work));
    }

    /**
     * Stops the app in order: long jobs are asked to stop between games, then
     * Spring shuts down (web requests finish first). The window stops the
     * database afterwards. A game cut off mid-analysis is safe: it is reset to
     * pending at the next start.
     */
    @PostMapping("/shutdown")
    public ResponseEntity<Map<String, Object>> shutdown(@RequestHeader(value = "X-Praxis-Token", required = false) String t) {
        if (!allowed(t)) return ResponseEntity.status(403).build();
        log.info("[desktop] shutdown requested by the window");
        analysis.requestStop();
        commentary.requestStop();
        Thread stopper = new Thread(() -> {
            try {
                Thread.sleep(300);   // let this answer reach the window first
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            System.exit(SpringApplication.exit(context, () -> 0));
        }, "desktop-shutdown");
        stopper.setDaemon(false);
        stopper.start();
        return ResponseEntity.accepted().body(Map.of("stopping", true));
    }

    private boolean allowed(String given) {
        return token.length > 0 && given != null
                && MessageDigest.isEqual(token, given.getBytes(StandardCharsets.UTF_8));
    }
}
