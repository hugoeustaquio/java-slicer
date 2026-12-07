package com.javaslicer.build;

import com.javaslicer.config.SlicerConfig;
import com.javaslicer.spi.VerificationResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class ProcessRunner {
    private static final Logger log = LoggerFactory.getLogger(ProcessRunner.class);

    private ProcessRunner() {}

    static VerificationResult run(Path workingDir, List<String> command, SlicerConfig config, long timeoutMinutes) {
        String cmdStr = String.join(" ", command);
        log.info("Running in {}: {}", workingDir, cmdStr);
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(workingDir.toFile());
        pb.redirectErrorStream(true);

        if (config != null && config.getProject().getJavaHome() != null && !config.getProject().getJavaHome().isBlank()) {
            pb.environment().put("JAVA_HOME", config.getProject().getJavaHome());
        }

        StringBuilder output = new StringBuilder();
        try {
            Process process = pb.start();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append('\n');
                }
            }
            boolean finished = process.waitFor(timeoutMinutes, TimeUnit.MINUTES);
            if (!finished) {
                process.destroyForcibly();
                return new VerificationResult(false, cmdStr, -1, output + "\nTimed out after " + timeoutMinutes + " minutes.");
            }
            int exit = process.exitValue();
            return new VerificationResult(exit == 0, cmdStr, exit, output.toString());
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return new VerificationResult(false, cmdStr, -1, "Failed to execute command: " + e.getMessage());
        }
    }
}
