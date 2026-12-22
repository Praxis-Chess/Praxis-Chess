package com.praxis.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * What the app was asked to do, for finding out later what went wrong: every
 * action (anything that is not a read), and every request that failed or was
 * slow. Reads that went well are left out: the pages poll, and would bury the
 * rest. The path only, never the query or the body, which can hold what the
 * player typed.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)   // after RequestGuard, which logs what it refuses
public class RequestLog extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RequestLog.class);
    static final long SLOW_MS = 3_000;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        String path = req.getRequestURI();
        return !path.startsWith("/api/") || path.startsWith("/api/client-log");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        long t0 = System.nanoTime();
        boolean threw = true;
        try {
            chain.doFilter(req, res);
            threw = false;
        } finally {
            // A streamed answer goes on after this: its time is the time until it began.
            long ms = (System.nanoTime() - t0) / 1_000_000;
            int status = threw ? 500 : res.getStatus();
            if (worthALine(req.getMethod(), status, ms)) {
                String line = "[request] " + req.getMethod() + " " + clean(req.getRequestURI()) + " " + status + " in " + ms + " ms";
                if (status >= 500) log.error(line);
                else if (status >= 400) log.warn(line);
                else log.info(line);
            }
        }
    }

    static boolean worthALine(String method, int status, long ms) {
        return !"GET".equals(method) && !"HEAD".equals(method) || status >= 400 || ms >= SLOW_MS;
    }

    private static String clean(String path) {
        String p = path.replaceAll("\\p{Cntrl}", "");
        return p.length() <= 200 ? p : p.substring(0, 200) + "…";
    }
}
