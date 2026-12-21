package com.praxis.config;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * How this copy of Praxis was installed, which decides what the app tells the
 * player to do when something is missing: a Docker command, a step for the
 * developer, or a plain sentence in the desktop app, where there is no terminal.
 *
 * {@code praxis-chess.install} names it (the desktop app's settings say
 * "desktop"); otherwise the Docker install is recognised by PRAXIS_SETUP_DIR,
 * which its compose file sets, and anything else is a developer's machine.
 */
@Component
public class Install {

    public enum Kind {
        DEV, DOCKER, DESKTOP;

        /** "dev", "docker", "desktop": the value the API sends. */
        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private final Kind kind;

    @Autowired
    public Install(Environment env) {
        this(resolve(env.getProperty("praxis-chess.install"), System.getenv("PRAXIS_SETUP_DIR")));
    }

    public Install(Kind kind) {
        this.kind = kind;
    }

    static Kind resolve(String configured, String setupDir) {
        if (configured != null && !configured.isBlank()) {
            try {
                return Kind.valueOf(configured.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException unknown) {
                // A typo must not stop the app: fall through to what the environment says.
            }
        }
        return setupDir != null && !setupDir.isBlank() ? Kind.DOCKER : Kind.DEV;
    }

    public Kind kind() {
        return kind;
    }

    public boolean docker() {
        return kind == Kind.DOCKER;
    }

    public boolean desktop() {
        return kind == Kind.DESKTOP;
    }
}
