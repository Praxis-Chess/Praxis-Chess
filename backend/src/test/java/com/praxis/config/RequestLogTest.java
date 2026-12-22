package com.praxis.config;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("The log of requests")
class RequestLogTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger(RequestLog.class);
    private final ListAppender<ILoggingEvent> lines = new ListAppender<>();

    @BeforeEach void listen() { lines.start(); logger.addAppender(lines); }
    @AfterEach void stop() { logger.detachAppender(lines); }

    private void ask(String method, String path, int status) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest(method, path);
        req.setQueryString("q=private");
        new RequestLog().doFilter(req, new MockHttpServletResponse(), (a, b) -> ((HttpServletResponse) b).setStatus(status));
    }

    @Test
    void writesActionsAndFailuresAndLeavesOutReadsThatWentWell() throws Exception {
        ask("GET", "/api/games", 200);
        ask("POST", "/api/client-log", 204);
        ask("GET", "/assets/index.js", 404);
        assertThat(lines.list).isEmpty();

        ask("POST", "/api/sync", 202);
        ask("GET", "/api/games/x", 404);
        ask("GET", "/api/insights", 500);
        assertThat(lines.list).extracting(ILoggingEvent::getLevel).containsExactly(Level.INFO, Level.WARN, Level.ERROR);
        assertThat(lines.list.get(0).getFormattedMessage()).startsWith("[request] POST /api/sync 202 in ");
        assertThat(lines.list).noneMatch(l -> l.getFormattedMessage().contains("private"));
    }

    @Test
    void aRequestThatThrewIsAFailureAndStillThrows() {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/games");
        assertThatThrownBy(() -> new RequestLog().doFilter(req, new MockHttpServletResponse(), (a, b) -> { throw new IllegalStateException("x"); }))
                .isInstanceOf(IllegalStateException.class);
        assertThat(lines.list).singleElement().satisfies(l -> assertThat(l.getFormattedMessage()).contains("/api/games 500"));
    }

    @Test
    void aSlowReadIsWritten() {
        assertThat(RequestLog.worthALine("GET", 200, RequestLog.SLOW_MS)).isTrue();
        assertThat(RequestLog.worthALine("GET", 200, RequestLog.SLOW_MS - 1)).isFalse();
    }
}
