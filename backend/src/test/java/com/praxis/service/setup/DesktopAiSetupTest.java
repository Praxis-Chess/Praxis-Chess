package com.praxis.service.setup;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The parts of "Set up AI" in the desktop app that need no network and no Ollama. */
@DisplayName("Setting up AI in the desktop app")
class DesktopAiSetupTest {

    @TempDir Path dir;

    @Test
    void readsTheReleasesModelfileAsPullModelsDoes() {
        Map<String, Object> f = DesktopAiSetup.parseModelfile("""
                FROM ./model.gguf
                TEMPLATE \"\"\"{{ .System }}
                <|im_start|>user
                {{ .Prompt }}<|im_end|>\"\"\"
                SYSTEM "You explain chess mistakes."
                PARAMETER temperature 0.2
                PARAMETER num_ctx 8192
                PARAMETER stop "<|im_end|>"
                PARAMETER stop "<|endoftext|>"
                """);
        assertThat((String) f.get("template")).startsWith("{{ .System }}").endsWith("<|im_end|>");
        assertThat(f.get("system")).isEqualTo("You explain chess mistakes.");
        @SuppressWarnings("unchecked")
        Map<String, Object> p = (Map<String, Object>) f.get("parameters");
        assertThat(p.get("temperature")).isEqualTo(0.2);
        assertThat(p.get("num_ctx")).isEqualTo(8192);
        assertThat(p.get("stop")).isEqualTo(List.of("<|im_end|>", "<|endoftext|>"));
    }

    @Test
    void aModelfileWithoutATemplateHasNone() {
        assertThat(DesktopAiSetup.parseModelfile("FROM x\n")).doesNotContainKey("template");
    }

    @Test
    void unpacksTheArchiveButNothingOutsideItsFolder() throws IOException {
        Path good = zip("good.zip", "ollama.exe", "lib/ollama/cuda.dll");
        DesktopAiSetup.unzip(good, dir.resolve("out"));
        assertThat(dir.resolve("out/ollama.exe")).exists();
        assertThat(dir.resolve("out/lib/ollama/cuda.dll")).exists();

        Path evil = zip("evil.zip", "../escaped.txt");
        assertThatThrownBy(() -> DesktopAiSetup.unzip(evil, dir.resolve("out2"))).hasMessageContaining("unsafe path");
        assertThat(dir.resolve("escaped.txt")).doesNotExist();
    }

    @Test
    void comparesOllamaVersionsByNumberNotByText() {
        assertThat(DesktopOllama.older("0.9.6", "0.23.1")).isTrue();
        assertThat(DesktopOllama.older("0.23.0", "0.23.1")).isTrue();
        assertThat(DesktopOllama.older("0.23.1", "0.23.1")).isFalse();
        assertThat(DesktopOllama.older("0.40.25", "0.23.1")).isFalse();
        assertThat(DesktopOllama.older("1.0.0", "0.23.1")).isFalse();
        assertThat(DesktopOllama.older("unknown", "0.23.1")).isFalse();
    }

    @Test
    void removingDeletesTheWholeFolderAndToleratesNone() throws IOException {
        Files.createDirectories(dir.resolve("models/blobs"));
        Files.writeString(dir.resolve("models/blobs/a"), "x");
        DesktopAiSetup.deleteTree(dir.resolve("models"));
        assertThat(dir.resolve("models")).doesNotExist();
        DesktopAiSetup.deleteTree(dir.resolve("never-there"));
        DesktopAiSetup.deleteTree(null);
    }

    @Test
    void thePinnedDownloadsAreTheTestedOnes() {
        assertThat(DesktopAiSetup.OLLAMA_URL).endsWith("/v0.40.25/ollama-windows-amd64.zip");
        assertThat(DesktopAiSetup.OLLAMA_SHA256).hasSize(64);
        assertThat(DesktopAiSetup.GGUF_SHA256).hasSize(64);
    }

    private Path zip(String name, String... entries) throws IOException {
        Path z = dir.resolve(name);
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(z))) {
            for (String e : entries) {
                out.putNextEntry(new ZipEntry(e));
                out.write(e.getBytes());
                out.closeEntry();
            }
        }
        return z;
    }
}
