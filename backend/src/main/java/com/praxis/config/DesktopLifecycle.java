package com.praxis.config;

import com.praxis.pipeline.AnalysisProgressTracker;
import com.praxis.service.backup.DesktopPreflight;
import com.praxis.service.diagnosis.LibraryDiagnosisJob;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Component;

/**
 * Stops the desktop app in order: long jobs are asked to stop between games,
 * then Spring shuts down (web requests finish first). The exit code tells the
 * window what to do next: 0, nothing (it stops the database); {@link
 * DesktopPreflight#RESTART}, start the app again (to finish a restore).
 */
@Component
@ConditionalOnProperty(prefix = "praxis-chess", name = "install", havingValue = "desktop")
public class DesktopLifecycle {

    private static final Logger log = LoggerFactory.getLogger(DesktopLifecycle.class);

    private final AnalysisProgressTracker analysis;
    private final LibraryDiagnosisJob commentary;
    private final ApplicationContext context;

    public DesktopLifecycle(AnalysisProgressTracker analysis, LibraryDiagnosisJob commentary, ApplicationContext context) {
        this.analysis = analysis;
        this.commentary = commentary;
        this.context = context;
    }

    /** Stops for good; the window stops the database afterwards. */
    public void stopSoon() {
        exitSoon(0, "stop");
    }

    /** Stops and asks the window to start the app again. */
    public void restartSoon(String why) {
        exitSoon(DesktopPreflight.RESTART, why);
    }

    private void exitSoon(int code, String why) {
        log.info("[desktop] {}: stopping (exit code {})", why, code);
        analysis.requestStop();
        commentary.requestStop();
        Thread stopper = new Thread(() -> {
            try {
                Thread.sleep(300);   // let the answer reach the page or the window first
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            System.exit(SpringApplication.exit(context, () -> code));
        }, "desktop-exit");
        stopper.setDaemon(false);
        stopper.start();
    }
}
