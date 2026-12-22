package com.praxis.service.backup;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The parts of the desktop backups that need no database: the same rules as
 * docker/backup/backup.sh, so snapshots move between the two installs. The
 * parts that run pg_dump and psql are checked by desktop/scripts/check-backups.ps1.
 */
@DisplayName("Desktop backups without a database")
class BackupEngineTest {

    @TempDir Path dir;

    private final ObjectMapper json = new ObjectMapper();

    private BackupEngine engine() {
        return new BackupEngine(new BackupEngine.Config(dir, dir.resolve("no-pg"), "127.0.0.1", 5436,
                "praxis_chess_user", "x", "praxis_chess", "1.0.0"));
    }

    private static Map<String, Long> counts(String dump) throws Exception {
        return BackupEngine.dumpCounts(new BufferedReader(new StringReader(dump)));
    }

    private Path gz(String name, String text) throws Exception {
        Path f = dir.resolve(name);
        try (var out = new GZIPOutputStream(Files.newOutputStream(f))) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
        return f;
    }

    @Test
    void countsTheRowsOfEachTableAsTheBashServiceDoes() throws Exception {
        Map<String, Long> c = counts("""
                SET statement_timeout = 0;
                COPY public.games (id, pgn) FROM stdin;
                1\tline one\\nstill one
                2\tx
                \\.
                COPY public."Mixed Case" (id) FROM stdin;
                7
                \\.
                COPY public.empty (id) FROM stdin;
                \\.
                CREATE INDEX x ON public.games USING btree (id);
                """);
        assertThat(c).containsExactlyInAnyOrderEntriesOf(Map.of("games", 2L, "Mixed Case", 1L, "empty", 0L));
    }

    @Test
    void theContentHashIgnoresWhatDiffersBetweenTwoDumpsOfTheSameData() throws Exception {
        Path a = dir.resolve("a.sql");
        Path b = dir.resolve("b.sql");
        Path c = dir.resolve("c.sql");
        Files.writeString(a, "-- Dumped by pg_dump version 17.6\n\\restrict abc\nCOPY public.games (id) FROM stdin;\n1\n\\.\n\\unrestrict abc\n");
        Files.writeString(b, "-- Dumped by pg_dump version 17.12\r\n\\restrict xyz\r\nCOPY public.games (id) FROM stdin;\r\n1\r\n\\.\r\n\\unrestrict xyz\r\n");
        Files.writeString(c, "-- Dumped by pg_dump version 17.6\nCOPY public.games (id) FROM stdin;\n2\n\\.\n");
        assertThat(BackupEngine.contentHash(a)).isEqualTo(BackupEngine.contentHash(b));
        assertThat(BackupEngine.contentHash(a)).isNotEqualTo(BackupEngine.contentHash(c));
    }

    @Test
    void theNameSaysWhenASnapshotWasTaken() {
        assertThat(BackupEngine.takenFromName("praxis-20261019-083000.sql.gz"))
                .isEqualTo(Instant.parse("2026-10-19T08:30:00Z").getEpochSecond());
        assertThat(BackupEngine.takenFromName("praxis-2026.sql.gz")).isZero();
        assertThat(BackupEngine.takenFromName("praxis-20261399-083000.sql.gz")).isZero();
    }

    @Test
    void onlyPraxisSnapshotNamesInsideTheFolderResolve() throws Exception {
        gz("praxis-20261019-083000.sql.gz", "x");
        BackupEngine e = engine();
        assertThat(e.resolve("praxis-20261019-083000.sql.gz")).isNotNull();
        assertThat(e.resolve("praxis-20261019-083001.sql.gz")).isNull();
        assertThat(e.resolve("..\\praxis-20261019-083000.sql.gz")).isNull();
        assertThat(e.resolve("../index.jsonl")).isNull();
        assertThat(e.resolve(null)).isNull();
    }

    @Test
    void aDamagedOrAlteredSnapshotIsRefused() throws Exception {
        BackupEngine e = engine();
        Path good = gz("praxis-20261019-083000.sql.gz", "COPY public.games (id) FROM stdin;\n1\n\\.\n");
        assertThat(e.checkFile(good)).isNull();
        Files.writeString(dir.resolve("praxis-20261019-083000.sql.gz.sha256"), BackupEngine.sha256(good) + "  x\n");
        assertThat(e.checkFile(good)).isNull();
        Files.writeString(dir.resolve("praxis-20261019-083000.sql.gz.sha256"), "0".repeat(64) + "  x\n");
        assertThat(e.checkFile(good)).isEqualTo("checksum mismatch");

        byte[] bytes = Files.readAllBytes(gz("praxis-20261019-090000.sql.gz", "COPY public.games (id) FROM stdin;\n1\n\\.\n"));
        Path cut = dir.resolve("praxis-20261019-090000.sql.gz");
        Files.write(cut, java.util.Arrays.copyOf(bytes, bytes.length - 6));
        assertThat(e.checkFile(cut)).contains("damaged");
    }

    @Test
    void snapshotsCopiedInByHandAreIndexedOnceAsImported() throws Exception {
        gz("praxis-20261019-083000.sql.gz", "COPY public.games (id) FROM stdin;\n1\n2\n\\.\n");
        gz("notes.sql.gz", "x");
        Files.writeString(dir.resolve("praxis-20261019-090000.sql.gz"), "not gzip");
        BackupEngine e = engine();
        e.importUnindexed();
        e.importUnindexed();

        List<String> lines = Files.readAllLines(dir.resolve("index.jsonl"));
        assertThat(lines).hasSize(1);
        JsonNode n = json.readTree(lines.getFirst());
        assertThat(n.path("file").asText()).isEqualTo("praxis-20261019-083000.sql.gz");
        assertThat(n.path("reason").asText()).isEqualTo("imported");
        assertThat(n.path("taken_epoch").asLong()).isEqualTo(Instant.parse("2026-10-19T08:30:00Z").getEpochSecond());
        assertThat(n.path("rows").path("games").asLong()).isEqualTo(2);
        assertThat(n.path("sha256").asText()).isEqualTo(BackupEngine.sha256(dir.resolve("praxis-20261019-083000.sql.gz")));
        assertThat(Files.readString(dir.resolve("praxis-20261019-083000.sql.gz.sha256")))
                .startsWith(n.path("sha256").asText() + "  praxis-20261019-083000.sql.gz");
        // the index line has backup.sh's fields, in its order
        assertThat(List.copyOf((java.util.Collection<String>) iterable(n.fieldNames()))).containsExactly(
                "file", "taken_at", "taken_epoch", "reason", "bytes", "sha256", "content_sha256", "rows", "seconds",
                "pg_version", "app_version");
    }

    @Test
    void statusJsonHasTheFieldsTheAppReads() throws Exception {
        BackupEngine e = engine();
        e.recordCheck(new BackupEngine.SnapResult(false, null, false, "pg_dump failed: no"));
        JsonNode s = json.readTree(Files.readString(dir.resolve("status.json")));
        assertThat(s.path("updated_epoch").asLong()).isGreaterThan(0);
        assertThat(s.path("last_check_result").asText()).isEqualTo("error");
        assertThat(s.path("last_error").asText()).isEqualTo("pg_dump failed: no");

        // a new engine (the next start) picks the last check up again
        BackupEngine again = engine();
        assertThat(again.lastCheckEpoch()).isEqualTo(s.path("last_check_epoch").asLong());
        again.recordCheck(new BackupEngine.SnapResult(true, "praxis-20261019-083000.sql.gz", true, null));
        JsonNode t = json.readTree(Files.readString(dir.resolve("status.json")));
        assertThat(t.path("last_check_result").asText()).isEqualTo("unchanged");
        assertThat(t.path("last_error").isNull()).isTrue();
    }

    @Test
    void halfWrittenLeftoversAreClearedButNothingElse() throws Exception {
        Path work = Files.createDirectories(dir.resolve(".work"));
        Files.writeString(work.resolve("praxis-20261019-083000.sql"), "x");
        Files.writeString(work.resolve("import-1.upload"), "x");
        Path snap = gz("praxis-20261019-083000.sql.gz", "x");
        engine().clearWork();
        try (var left = Files.list(work)) {
            assertThat(left.toList()).isEmpty();
        }
        assertThat(snap).exists();
    }

    @Test
    void aBadReasonIsRefusedBeforeAnythingRuns() {
        var r = engine().snapshot("Before Update!");
        assertThat(r.ok()).isFalse();
        assertThat(r.error()).contains("lowercase");
    }

    private static <T> java.util.Collection<T> iterable(java.util.Iterator<T> it) {
        java.util.List<T> out = new java.util.ArrayList<>();
        it.forEachRemaining(out::add);
        return out;
    }
}
