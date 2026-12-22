package com.praxis.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Opening the desktop app's logs folder")
class DesktopLogsControllerTest {

    @TempDir Path dir;

    @Test
    void opensTheLogsFolder() {
        List<Path> opened = new ArrayList<>();
        assertThat(new DesktopLogsController(dir, opened::add).open().getStatusCode().value()).isEqualTo(200);
        assertThat(opened).containsExactly(dir);
    }

    @Test
    void saysWhyItCouldNot() {
        assertThat(new DesktopLogsController(null, p -> {}).open().getStatusCode().value()).isEqualTo(404);
        assertThat(new DesktopLogsController(dir.resolve("gone"), p -> {}).open().getStatusCode().value()).isEqualTo(404);
        var r = new DesktopLogsController(dir, p -> { throw new IOException("no"); }).open();
        assertThat(r.getStatusCode().value()).isEqualTo(500);
        assertThat(r.getBody()).containsKey("error");
    }
}
