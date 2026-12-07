package com.javaslicer.prune;

import com.javaslicer.config.SlicerConfig;
import com.javaslicer.model.KeepSet;
import com.javaslicer.model.ProgramGraph;
import com.javaslicer.model.TypeNode;
import com.javaslicer.spi.ProjectModel;
import com.javaslicer.spi.SourcePruner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Emits pruned Java source files and build files into the output directory,
 * preserving original module structure and formatting.
 */
public final class OpenRewriteSourcePruner implements SourcePruner {
    private static final Logger log = LoggerFactory.getLogger(OpenRewriteSourcePruner.class);

    private final OpenRewriteJavaFilePruner javaFilePruner = new OpenRewriteJavaFilePruner();
    private final BuildFilePruner buildFilePruner = new BuildFilePruner();

    @Override
    public void pruneAndEmit(
            ProjectModel project,
            ProgramGraph graph,
            KeepSet keepSet,
            SlicerConfig config,
            Path outputDir
    ) {
        try {
            Files.createDirectories(outputDir);

            // Group kept project types by their source .java file (nested classes share a file)
            Map<Path, List<TypeNode>> typesByFile = new LinkedHashMap<>();
            for (String fqn : keepSet.keptProjectTypeFqns(graph)) {
                graph.getType(fqn).ifPresent(t -> {
                    if (t.sourceFile() != null && Files.isRegularFile(t.sourceFile())) {
                        typesByFile.computeIfAbsent(t.sourceFile(), k -> new ArrayList<>()).add(t);
                    }
                });
            }

            Set<String> keptModuleIds = computeKeptModulesWithAncestors(project, keepSet, graph);

            int writtenFiles = 0;
            for (Path sourceFile : typesByFile.keySet()) {
                Path relative = project.rootDir().relativize(sourceFile);
                Path targetFile = outputDir.resolve(relative);
                Files.createDirectories(targetFile.getParent());

                String original = Files.readString(sourceFile, StandardCharsets.UTF_8);
                String pruned = javaFilePruner.pruneSource(original, graph, keepSet, config);
                Files.writeString(targetFile, pruned, StandardCharsets.UTF_8);
                writtenFiles++;
            }

            // Also copy package-info.java files in packages that have retained classes
            copyRelevantPackageInfoFiles(project, typesByFile.keySet(), outputDir);

            buildFilePruner.emitBuildFiles(project, graph, keepSet, config, outputDir, keptModuleIds);
            log.info("Emitted {} pruned Java source files across {} kept module(s) to {}",
                    writtenFiles, keptModuleIds.size(), outputDir);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to emit sliced project to " + outputDir, e);
        }
    }

    private void copyRelevantPackageInfoFiles(ProjectModel project, Set<Path> keptSourceFiles, Path outputDir) throws IOException {
        Set<Path> dirs = new HashSet<>();
        for (Path f : keptSourceFiles) {
            if (f.getParent() != null) {
                dirs.add(f.getParent());
            }
        }
        for (Path dir : dirs) {
            Path pkgInfo = dir.resolve("package-info.java");
            if (Files.isRegularFile(pkgInfo)) {
                Path target = outputDir.resolve(project.rootDir().relativize(pkgInfo));
                Files.createDirectories(target.getParent());
                Files.copy(pkgInfo, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private Set<String> computeKeptModulesWithAncestors(ProjectModel project, KeepSet keepSet, ProgramGraph graph) {
        Map<String, ProjectModel.ModuleModel> byId = new HashMap<>();
        for (ProjectModel.ModuleModel m : project.modules()) {
            byId.put(m.moduleId(), m);
        }

        Set<String> kept = new LinkedHashSet<>(keepSet.keptModuleIds(graph));
        if (kept.isEmpty() && !project.modules().isEmpty()) {
            kept.add(project.modules().get(0).moduleId());
        }

        // Always include ancestor aggregator modules so parent POM / root settings stay intact
        List<String> snapshot = new ArrayList<>(kept);
        for (String id : snapshot) {
            String curr = id;
            while (curr != null) {
                kept.add(curr);
                ProjectModel.ModuleModel m = byId.get(curr);
                curr = m != null ? m.parentModuleId() : null;
            }
        }
        return kept;
    }
}
