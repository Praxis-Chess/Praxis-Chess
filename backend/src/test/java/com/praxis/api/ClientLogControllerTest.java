package com.praxis.api;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Errors from the page, in the server's log")
class ClientLogControllerTest {

    private final Logger page = (Logger) LoggerFactory.getLogger("com.praxis.page");
    private final ListAppender<ILoggingEvent> lines = new ListAppender<>();
    private final ClientLogController c =
            new ClientLogController(Clock.fixed(Instant.parse("2026-12-22T10:00:00Z"), ZoneOffset.UTC));

    @BeforeEach void listen() { lines.start(); page.addAppender(lines); }
    @AfterEach void stop() { page.detachAppender(lines); }

    private static ClientLogController.Entry entry(String message, String stack) {
        return new ClientLogController.Entry("page", message, stack, "/settings", true);
    }

    @Test
    void saysWhatFailedAndWhere() {
        assertThat(c.add(entry("Cannot read properties of undefined (reading 'slice')", "TypeError: x\n  at BackupsCard")).getStatusCode().value())
                .isEqualTo(204);
        assertThat(lines.list).singleElement().satisfies(l -> assertThat(l.getFormattedMessage()).isEqualTo(
                "[page] Cannot read properties of undefined (reading 'slice') (on /settings, sample games)\n    | TypeError: x\n    | at BackupsCard"));
    }

    @Test
    void textFromAPageCannotPassForALineOfTheServers() {
        String s = ClientLogController.line(new ClientLogController.Entry("page\n2026", "a\r\n2026-12-22 ERROR fake", "x\n2026-12-22 INFO fake", "/p\nq", false));
        assertThat(s.lines().skip(1)).allMatch(l -> l.startsWith("    | "));
        assertThat(s.lines().findFirst()).hasValue("[page 2026] a 2026-12-22 ERROR fake (on /p q)");
    }

    @Test
    void longTextIsCutAndAFailingLoopDoesNotFillTheLog() {
        assertThat(ClientLogController.line(entry("m".repeat(9_000), "s".repeat(90_000))).length()).isLessThan(5_000);
        for (int i = 0; i < 500; i++) c.add(entry("again", null));
        assertThat(lines.list).hasSize(ClientLogController.PER_MINUTE);
    }

    @Test
    void anEmptyEntryIsRefused() {
        assertThat(c.add(entry(" ", null)).getStatusCode().value()).isEqualTo(400);
        assertThat(lines.list).isEmpty();
    }
}
