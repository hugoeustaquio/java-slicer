package com.javaslicer.index;

import com.javaslicer.model.ArtifactNode;
import com.javaslicer.model.ProgramGraph;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Indexes external dependency JARs to map every class FQN to its originating Maven/Gradle artifact.
 */
public final class JarSymbolIndex {
    private static final Logger log = LoggerFactory.getLogger(JarSymbolIndex.class);

    public int indexArtifacts(List<ArtifactNode> artifacts, ProgramGraph graph) {
        int mappedClasses = 0;
        for (ArtifactNode artifact : artifacts) {
            Path jarPath = artifact.jarPath();
            if (jarPath == null || !Files.isRegularFile(jarPath) || !jarPath.toString().endsWith(".jar")) {
                continue;
            }
            try (ZipFile zip = new ZipFile(jarPath.toFile())) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (name.endsWith(".class") && !name.equals("module-info.class") && !name.startsWith("META-INF/")) {
                        String fqn = name.substring(0, name.length() - 6).replace('/', '.');
                        graph.registerTypeArtifact(fqn, artifact);
                        mappedClasses++;
                    }
                }
            } catch (IOException e) {
                log.debug("Skipping unreadable JAR {}: {}", jarPath, e.getMessage());
            }
        }
        return mappedClasses;
    }
}
