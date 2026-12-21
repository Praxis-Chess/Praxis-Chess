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
import java.net.URI;
import java.util.Locale;
import java.util.Set;

/**
 * Praxis has no login: it trusts whoever can reach it. Two ways a web page the
 * player happens to open could otherwise reach it through their own browser:
 *
 * <ol>
 *   <li><b>A form or script on another site posting here.</b> CORS stops that
 *       page from reading the answer, not from sending the request, so a POST
 *       could still start a sync or a re-analysis. Refused: a state-changing
 *       request whose Origin is another site. Same-site requests (the app
 *       itself, from any address), loopback origins (the Vite dev server) and
 *       requests without an Origin (curl, scripts) pass.</li>
 *   <li><b>DNS rebinding</b>: a site whose name is made to point at 127.0.0.1,
 *       so the browser treats Praxis as part of that site. Refused in the
 *       desktop app, which is only ever opened as 127.0.0.1 or localhost: any
 *       other Host header. The Docker install may be reached by its LAN
 *       address on purpose, so there it is not applied.</li>
 * </ol>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestGuard extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RequestGuard.class);
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]", "::1");

    private final Install install;

    public RequestGuard(Install install) {
        this.install = install;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String refusal = refusal(req.getMethod(), req.getHeader("Host"), req.getHeader("Origin"),
                req.getHeader("Sec-Fetch-Site"), install.desktop());
        if (refusal != null) {
            log.warn("[guard] refused {} {}: {}", req.getMethod(), req.getRequestURI(), refusal);
            res.sendError(HttpServletResponse.SC_FORBIDDEN, refusal);
            return;
        }
        chain.doFilter(req, res);
    }

    /** Why the request is refused, or null when it may pass. */
    static String refusal(String method, String host, String origin, String fetchSite, boolean desktop) {
        if (desktop && !LOOPBACK.contains(hostName(host))) {
            return "the desktop app answers only to 127.0.0.1 and localhost";
        }
        if (method == null || SAFE_METHODS.contains(method.toUpperCase(Locale.ROOT))) return null;
        if (origin == null || origin.isBlank()) {
            // No Origin: not a browser, or an old one. Browsers that send
            // Sec-Fetch-Site say where a request came from even without it.
            return "cross-site".equals(fetchSite) ? "a request from another site" : null;
        }
        if ("null".equals(origin)) return "a request from a page with no origin";
        String from = authority(origin);
        if (from == null) return "an unreadable Origin";
        if (from.equalsIgnoreCase(host == null ? "" : host.trim())) return null;   // same site
        if (LOOPBACK.contains(hostName(from))) return null;                        // this computer
        return "a request from another site";
    }

    /** "http://localhost:5173" → "localhost:5173"; null when it is not a URL. */
    private static String authority(String origin) {
        try {
            String a = URI.create(origin.trim()).getRawAuthority();
            return a == null || a.isBlank() ? null : a;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** "localhost:8096" → "localhost", "[::1]:8096" → "[::1]". */
    static String hostName(String authority) {
        if (authority == null) return "";
        String a = authority.trim().toLowerCase(Locale.ROOT);
        if (a.startsWith("[")) {
            int end = a.indexOf(']');
            return end < 0 ? a : a.substring(0, end + 1);
        }
        int colon = a.indexOf(':');
        return colon < 0 ? a : a.substring(0, colon);
    }
}
