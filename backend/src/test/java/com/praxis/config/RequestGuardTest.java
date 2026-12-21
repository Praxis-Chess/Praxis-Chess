package com.praxis.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Request guard")
class RequestGuardTest {

    private static String dev(String method, String host, String origin) {
        return RequestGuard.refusal(method, host, origin, null, false);
    }

    private static String desktop(String method, String host, String origin) {
        return RequestGuard.refusal(method, host, origin, null, true);
    }

    @Test
    void anotherSiteCannotPostToPraxis() {
        assertThat(dev("POST", "localhost:8086", "https://evil.example")).isNotNull();
        assertThat(dev("DELETE", "localhost:8086", "http://192.168.1.9:3000")).isNotNull();
        assertThat(dev("POST", "localhost:8086", "null")).isNotNull();
    }

    @Test
    void theAppItselfAndThisComputerMayPost() {
        assertThat(dev("POST", "localhost:8086", "http://localhost:8086")).isNull();
        assertThat(dev("POST", "localhost:8086", "http://localhost:5173")).isNull();   // the Vite dev server
        assertThat(dev("POST", "127.0.0.1:8086", "http://127.0.0.1:8086")).isNull();
        assertThat(dev("POST", "[::1]:8086", "http://[::1]:8086")).isNull();
    }

    /** The Docker install may be opened by its LAN address on purpose: same site is same site. */
    @Test
    void aLanAddressIsFineWhenThePageCameFromIt() {
        assertThat(dev("POST", "192.168.1.5:8086", "http://192.168.1.5:8086")).isNull();
        assertThat(dev("GET", "192.168.1.5:8086", null)).isNull();
    }

    @Test
    void readingIsNeverRefusedForItsOrigin() {
        assertThat(dev("GET", "localhost:8086", "https://evil.example")).isNull();
    }

    @Test
    void scriptsWithoutAnOriginPassUnlessTheBrowserSaysCrossSite() {
        assertThat(dev("POST", "localhost:8086", null)).isNull();
        assertThat(RequestGuard.refusal("POST", "localhost:8086", null, "cross-site", false)).isNotNull();
        assertThat(RequestGuard.refusal("POST", "localhost:8086", null, "same-origin", false)).isNull();
    }

    /** DNS rebinding: a name that points at 127.0.0.1 is still another site. */
    @Test
    void theDesktopAppAnswersOnlyToLoopbackNames() {
        assertThat(desktop("GET", "evil.example:8096", null)).isNotNull();
        assertThat(desktop("GET", "192.168.1.5:8096", null)).isNotNull();
        assertThat(desktop("GET", null, null)).isNotNull();
        assertThat(desktop("GET", "127.0.0.1:8096", null)).isNull();
        assertThat(desktop("GET", "localhost:8096", null)).isNull();
        assertThat(desktop("GET", "[::1]:8096", null)).isNull();
    }

    @Test
    void hostNamesAreReadWithoutTheirPort() {
        assertThat(RequestGuard.hostName("LocalHost:8096")).isEqualTo("localhost");
        assertThat(RequestGuard.hostName("[::1]:8096")).isEqualTo("[::1]");
        assertThat(RequestGuard.hostName("127.0.0.1")).isEqualTo("127.0.0.1");
    }
}
