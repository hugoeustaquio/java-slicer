package com.javaslicer.prune;

import com.javaslicer.config.SlicerConfig;
import com.javaslicer.model.KeepSet;
import com.javaslicer.model.ProgramGraph;
import com.javaslicer.spi.ProjectModel;
import com.javaslicer.spi.ResourceStrategy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.*;
import java.util.List;
import java.util.Set;

/**
 * MVP resource strategy: copies {@code src/main/resources} verbatim for every kept module,
 * honoring optional {@code resources.excludePatterns}.
 */
public final class CopyAllResourceStrategy implements ResourceStrategy {
    private static final Logger log = LoggerFactory.getLogger(CopyAllResourceStrategy.class);

    @Override
    public boolean supports(SlicerConfig.ResourceStrategyType type) {
        return type == SlicerConfig.ResourceStrategyType.COPY_ALL;
    }

    @Override
    public void emitResources(
            ProjectModel project,
            ProgramGraph graph,
            KeepSet keepSet,
            SlicerConfig config,
            Path outputDir
    ) {
        Set<String> keptModules = keepSet.keptModuleIds(graph);
        List<PathMatcher> excludes = config.getResources().getExcludePatterns().stream()
                .map(p -> FileSystems.getDefault().getPathMatcher("glob:" + p))
                .toList();

        int copied = 0;
        for (ProjectModel.ModuleModel module : project.modules()) {
            if (!keptModules.isEmpty() && !keptModules.contains(module.moduleId())) {
                continue;
            }
            for (Path resDir : module.resourceDirs()) {
                if (!Files.isDirectory(resDir)) {
                    continue;
                }
                try (var stream = Files.walk(resDir)) {
                    for (Path src : stream.toList()) {
                        if (!Files.isRegularFile(src)) {
                            continue;
                        }
                        Path relToRes = resDir.relativize(src);
                        if (isExcluded(relToRes, excludes)) {
                            continue;
                        }
                        Path dst = outputDir.resolve(project.rootDir().relativize(src));
                        Files.createDirectories(dst.getParent());
                        Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING);
                        copied++;
                    }
                } catch (IOException e) {
                    throw new IllegalStateException("Failed to copy resources from " + resDir, e);
                }
            }
        }
        log.info("Copied {} resource file(s) using COPY_ALL strategy", copied);
    }

    private boolean isExcluded(Path relativePath, List<PathMatcher> excludes) {
        for (PathMatcher matcher : excludes) {
            if (matcher.matches(relativePath)) {
                return true;
            }
        }
        return false;
    }
}
