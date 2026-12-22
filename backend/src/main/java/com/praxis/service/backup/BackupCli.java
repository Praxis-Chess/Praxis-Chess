package com.praxis.service.backup;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.Path;
import java.util.Map;

/**
 * The desktop app's backups from a terminal, without starting the app: for
 * desktop/scripts/check-backups.ps1, and for support. Uses the same variables
 * the window sets (PRAXIS_BACKUPS, PRAXIS_PG_BIN, PRAXIS_DB_PORT, POSTGRES_PASSWORD).
 * <pre>
 *   java -cp "app\praxis-chess.jar;app\lib\*" com.praxis.service.backup.BackupCli snapshot [reason]
 *   … verify [file] | restore &lt;file&gt; | import | counts | file-counts &lt;file&gt;
 * </pre>
 * Prints one line of JSON; exit code 1 when the step failed. A restore needs
 * the app stopped.
 */
public final class BackupCli {

    private BackupCli() {}

    public static void main(String[] args) throws Exception {
        BackupEngine.Config c = BackupEngine.fromEnvironment(BackupCli.class.getPackage().getImplementationVersion());
        if (c == null || args.length == 0) {
            System.err.println("Set PRAXIS_BACKUPS, PRAXIS_PG_BIN, PRAXIS_DB_PORT and POSTGRES_PASSWORD, then: "
                    + "snapshot [reason] | verify [file] | restore <file> | import | counts | file-counts <file>");
            System.exit(2);
        }
        // Without Spring, logback prints everything down to DEBUG: the engine's own lines are enough.
        if (org.slf4j.LoggerFactory.getILoggerFactory() instanceof ch.qos.logback.classic.LoggerContext ctx) {
            ctx.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).setLevel(ch.qos.logback.classic.Level.INFO);
        }
        BackupEngine e = new BackupEngine(c);
        String arg = args.length > 1 ? args[1] : null;
        ObjectMapper json = new ObjectMapper();
        Object out;
        boolean ok;
        switch (args[0]) {
            case "snapshot" -> {
                BackupEngine.SnapResult r = e.snapshot(arg == null ? "manual" : arg);
                e.recordCheck(r);
                out = r;
                ok = r.ok();
            }
            case "verify" -> {
                ok = e.verify(arg);
                out = Map.of("ok", ok);
            }
            case "restore" -> {
                BackupEngine.RestoreResult r = e.restore(arg);
                out = r;
                ok = r.ok();
            }
            case "import" -> {
                e.importUnindexed();
                out = Map.of("ok", true);
                ok = true;
            }
            case "counts" -> {
                Map<String, Long> counts = e.dbCounts(c.db());
                out = counts == null ? Map.of("error", "the database does not answer") : counts;
                ok = counts != null;
            }
            case "file-counts" -> {
                Path f = e.resolve(arg);
                out = f == null ? Map.of("error", "no such snapshot: " + arg) : e.snapshotCounts(f);
                ok = f != null;
            }
            default -> {
                System.err.println("unknown command: " + args[0]);
                System.exit(2);
                return;
            }
        }
        System.out.println(json.writeValueAsString(out));
        System.exit(ok ? 0 : 1);
    }
}
