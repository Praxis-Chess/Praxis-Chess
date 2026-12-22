package com.praxis.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;

/**
 * Errors that happen in the page, written to the server's log: an error in the
 * browser is otherwise seen by nobody. The page sends what failed and where; it
 * sends no game data, and nothing leaves this computer.
 */
@RestController
@RequestMapping("/api/client-log")
public class ClientLogController {

    private static final Logger log = LoggerFactory.getLogger("com.praxis.page");
    static final int PER_MINUTE = 30;
    private static final int MAX_MESSAGE = 500;
    private static final int MAX_STACK = 4_000;

    /**
     * @param kind    "page" (a page could not be drawn) or "script" (any other uncaught error)
     * @param page    the path it happened on
     * @param sample  the sample games were on
     */
    public record Entry(String kind, String message, String stack, String page, boolean sample) {}

    private final Clock clock;
    private long minute;
    private int inMinute;

    public ClientLogController() {
        this(Clock.systemUTC());
    }

    ClientLogController(Clock clock) {
        this.clock = clock;
    }

    @PostMapping
    public ResponseEntity<Void> add(@RequestBody Entry e) {
        if (e == null || e.message() == null || e.message().isBlank()) return ResponseEntity.badRequest().build();
        if (allowed()) log.error("{}", line(e));
        return ResponseEntity.noContent().build();
    }

    /** A page failing in a loop must not fill the log. */
    private synchronized boolean allowed() {
        long now = clock.millis() / 60_000;
        if (now != minute) {
            minute = now;
            inMinute = 0;
        }
        return ++inMinute <= PER_MINUTE;
    }

    static String line(Entry e) {
        String where = one(e.page(), 200);
        StringBuilder s = new StringBuilder("[").append(one(e.kind(), 20)).append("] ").append(one(e.message(), MAX_MESSAGE))
                .append(" (on ").append(where.isEmpty() ? "?" : where).append(e.sample() ? ", sample games" : "").append(")");
        if (e.stack() != null && !e.stack().isBlank()) {
            // Every line is marked, so text from a page can never pass for a log line of the server's own.
            cut(e.stack(), MAX_STACK).lines().filter(l -> !l.isBlank())
                    .forEach(l -> s.append("\n    | ").append(one(l, 300)));
        }
        return s.toString();
    }

    /** One line, without control characters. */
    private static String one(String text, int max) {
        return text == null ? "" : cut(text.replaceAll("[\\p{Cntrl}\\u2028\\u2029]+", " ").trim(), max);
    }

    private static String cut(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }
}
