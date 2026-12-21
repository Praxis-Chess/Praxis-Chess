package com.praxis.config;

import com.praxis.service.analysis.StockfishService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Install kind and engine threads")
class InstallTest {

    @Test
    void theSettingWinsThenDockerIsRecognisedThenDev() {
        assertThat(Install.resolve("desktop", null)).isEqualTo(Install.Kind.DESKTOP);
        assertThat(Install.resolve(" Desktop ", "/setup")).isEqualTo(Install.Kind.DESKTOP);
        assertThat(Install.resolve(null, "/setup")).isEqualTo(Install.Kind.DOCKER);
        assertThat(Install.resolve("", "")).isEqualTo(Install.Kind.DEV);
        assertThat(Install.resolve("typo", null)).isEqualTo(Install.Kind.DEV);   // a typo does not stop the app
        assertThat(Install.Kind.DESKTOP.key()).isEqualTo("desktop");
    }

    @Test
    void theEngineLeavesOneCoreFree() {
        assertThat(StockfishService.threadsFor(16, 6)).isEqualTo(6);
        assertThat(StockfishService.threadsFor(4, 6)).isEqualTo(3);
        assertThat(StockfishService.threadsFor(2, 6)).isEqualTo(1);
        assertThat(StockfishService.threadsFor(1, 6)).isEqualTo(1);
        assertThat(StockfishService.threadsFor(8, 2)).isEqualTo(2);
    }
}
