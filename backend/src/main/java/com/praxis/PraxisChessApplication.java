package com.praxis;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableAsync;

import com.praxis.config.AiProperties;
import com.praxis.config.AppProperties;
import com.praxis.config.BackupProperties;
import com.praxis.config.ReportProperties;
import com.praxis.service.backup.DesktopPreflight;
import com.praxis.service.setup.DesktopOllama;

import java.nio.file.Files;
import java.nio.file.Path;

@SpringBootApplication
@EnableAsync
@EnableConfigurationProperties({AppProperties.class, AiProperties.class, BackupProperties.class, ReportProperties.class})
public class PraxisChessApplication {

    public static void main(String[] args) {
        // The desktop app only: a restore asked for in Settings, or a snapshot before a new build first starts;
        // and which Ollama to talk to (the player's running one, or ours).
        DesktopPreflight.run(version(), build());
        DesktopOllama.chooseUrl();
        SpringApplication.run(PraxisChessApplication.class, args);
    }

    static String version() {
        return PraxisChessApplication.class.getPackage().getImplementationVersion();
    }

    /** The version plus the JAR's size and time; null when not started from a JAR (the IDE). */
    static String build() {
        try {
            Path jar = Path.of(PraxisChessApplication.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (!Files.isRegularFile(jar)) return null;
            return version() + "+" + Files.size(jar) + "-" + Files.getLastModifiedTime(jar).toMillis();
        } catch (Exception e) {
            return null;
        }
    }
}
