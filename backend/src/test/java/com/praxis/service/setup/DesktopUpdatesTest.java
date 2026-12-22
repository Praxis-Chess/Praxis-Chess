package com.praxis.service.setup;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** Settings → Updates in the desktop app, with GitHub's answer given by the test. */
@DisplayName("Checking for a newer desktop version")
class DesktopUpdatesTest {

    @TempDir Path dir;

    private static String release(String tag, boolean draft, boolean pre, String asset) {
        return """
                {"tag_name":"%s","draft":%s,"prerelease":%s,
                 "html_url":"https://github.com/Praxis-Chess/Praxis-Chess/releases/tag/%s",
                 "published_at":"2027-01-03T10:00:00Z",
                 "assets":[{"name":"%s"},{"name":"praxis-chess-backend.tar"}]}
                """.formatted(tag, draft, pre, tag, asset);
    }

    private static String list(String... releases) {
        return "[" + String.join(",", releases) + "]";
    }

    private static final Clock NOW = Clock.fixed(Instant.parse("2027-01-05T08:00:00Z"), ZoneOffset.UTC);

    @Test
    void picksTheNewestPublishedReleaseThatHasTheInstaller() throws IOException {
        DesktopUpdates u = new DesktopUpdates(dir, "1.6.0", () -> "[]", NOW);
        var best = u.newest(list(
                release("v1.8.0", true, false, "Praxis-Chess-1.8.0-setup.exe"),     // a draft
                release("v1.7.1", false, true, "Praxis-Chess-1.7.1-setup.exe"),     // a pre-release
                release("v1.7.2", false, false, "docker-only.txt"),                 // no installer
                release("v1.10.0", false, false, "Praxis-Chess-1.10.0-setup.exe"),  // 10 > 7: numbers, not text
                release("v1.7.0", false, false, "Praxis-Chess-1.7.0-setup.exe")));
        assertThat(best.version()).isEqualTo("1.10.0");
        assertThat(best.url()).isEqualTo("https://github.com/Praxis-Chess/Praxis-Chess/releases/tag/v1.10.0");
    }

    @Test
    void ignoresALinkThatIsNotTheProjectsReleasePage() throws IOException {
        DesktopUpdates u = new DesktopUpdates(dir, "1.6.0", () -> "[]", NOW);
        String elsewhere = release("v9.0.0", false, false, "Praxis-Chess-9.0.0-setup.exe")
                .replace("https://github.com/Praxis-Chess/Praxis-Chess/releases/tag/v9.0.0", "https://example.com/v9");
        assertThat(u.newest(list(elsewhere))).isNull();
    }

    @Test
    void saysNewerOnlyWhenTheReleaseIsAboveThisVersion() {
        String body = list(release("v1.7.0", false, false, "Praxis-Chess-1.7.0-setup.exe"));
        DesktopUpdates older = new DesktopUpdates(dir, "1.6.3", () -> body, NOW);
        older.checkOnce();
        assertThat(older.status().newer()).isTrue();

        DesktopUpdates same = new DesktopUpdates(dir, "1.7.0", () -> body, NOW);
        same.checkOnce();
        assertThat(same.status().newer()).isFalse();
        assertThat(same.status().latest().version()).isEqualTo("1.7.0");

        DesktopUpdates dev = new DesktopUpdates(dir, null, () -> body, NOW);
        dev.checkOnce();
        assertThat(dev.status().current()).isNull();
        assertThat(dev.status().newer()).isFalse();
    }

    @Test
    void asksGitHubAtMostOnceADayAndNotAtAllWhenTurnedOff() {
        AtomicInteger asked = new AtomicInteger();
        String body = list(release("v1.7.0", false, false, "Praxis-Chess-1.7.0-setup.exe"));
        DesktopUpdates u = new DesktopUpdates(dir, "1.6.0", () -> { asked.incrementAndGet(); return body; }, NOW);

        u.status();
        await().atMost(Duration.ofSeconds(5)).until(() -> u.status().checkedAt() != null && !u.status().checking());
        u.status();
        u.status();
        assertThat(asked.get()).isEqualTo(1);

        DesktopUpdates off = new DesktopUpdates(dir, "1.6.0", () -> { asked.incrementAndGet(); return body; }, NOW);
        off.setEnabled(false);
        assertThat(Files.exists(dir.resolve("updates.json"))).isTrue();
        off.status();
        assertThat(off.status().check()).isFalse();
        assertThat(asked.get()).isEqualTo(1);

        off.setEnabled(true);
        assertThat(Files.exists(dir.resolve("updates.json"))).isFalse();
    }

    @Test
    void aFailedCheckSaysWhyAndKeepsTheLastAnswer() {
        String body = list(release("v1.7.0", false, false, "Praxis-Chess-1.7.0-setup.exe"));
        AtomicInteger calls = new AtomicInteger();
        DesktopUpdates u = new DesktopUpdates(dir, "1.6.0", () -> {
            if (calls.incrementAndGet() > 1) throw new IOException("timed out");
            return body;
        }, NOW);
        u.checkOnce();
        u.checkOnce();
        var s = u.status();
        assertThat(s.error()).contains("timed out");
        assertThat(s.latest().version()).isEqualTo("1.7.0");
        assertThat(s.newer()).isTrue();
    }

    @Test
    void comparesVersionsByTheirNumbers() {
        assertThat(DesktopUpdates.compare("1.10.0", "1.9.9")).isPositive();
        assertThat(DesktopUpdates.compare("v2.0.0", "1.99.99")).isPositive();
        assertThat(DesktopUpdates.compare("1.6.0", "1.6.0")).isZero();
        assertThat(DesktopUpdates.compare("1.6.0", "1.6.1")).isNegative();
    }
}
