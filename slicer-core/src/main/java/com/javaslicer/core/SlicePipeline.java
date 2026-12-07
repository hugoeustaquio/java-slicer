package com.javaslicer.core;

import com.javaslicer.config.SlicerConfig;
import com.javaslicer.model.KeepSet;
import com.javaslicer.model.ProgramGraph;
import com.javaslicer.spi.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Orchestrates the 5-stage java-slicer pipeline:
 * Build Load -> ASM Index -> Fixpoint Expand -> Prune & Emit -> Verify & Report.
 */
public final class SlicePipeline {
    private static final Logger log = LoggerFactory.getLogger(SlicePipeline.class);

    private final List<BuildToolAdapter> buildAdapters;
    private final BytecodeIndexer bytecodeIndexer;
    private final List<FrameworkPlugin> allPlugins;
    private final SourcePruner sourcePruner;
    private final List<ResourceStrategy> resourceStrategies;
    private final SlicingEngine slicingEngine = new SlicingEngine();
    private final SliceReportGenerator reportGenerator = new SliceReportGenerator();

    public SlicePipeline(
            List<BuildToolAdapter> buildAdapters,
            BytecodeIndexer bytecodeIndexer,
            List<FrameworkPlugin> allPlugins,
            SourcePruner sourcePruner,
            List<ResourceStrategy> resourceStrategies
    ) {
        this.buildAdapters = buildAdapters;
        this.bytecodeIndexer = bytecodeIndexer;
        this.allPlugins = allPlugins;
        this.sourcePruner = sourcePruner;
        this.resourceStrategies = resourceStrategies;
    }

    public SliceResult execute(SlicerConfig config, boolean dryRun) {
        Path sourceDir = Path.of(config.getProject().getSource()).toAbsolutePath().normalize();
        if (!Files.isDirectory(sourceDir)) {
            throw new IllegalArgumentException("Source directory does not exist: " + sourceDir);
        }

        // Stage 1: Build Loader
        BuildToolAdapter adapter = resolveBuildAdapter(sourceDir, config.getProject().resolvedBuildTool());
        log.info("Stage 1: Loading project at {} using {}", sourceDir, adapter.toolType());
        ProjectModel project = adapter.loadProject(sourceDir, config);

        // Stage 2: Semantic Indexer + Plugin Indexers
        log.info("Stage 2: Indexing bytecode and project resources");
        ProgramGraph graph = new ProgramGraph();
        bytecodeIndexer.index(project, graph);

        List<FrameworkPlugin> activePlugins = allPlugins.stream()
                .filter(p -> p.isEnabled(config))
                .toList();
        for (FrameworkPlugin plugin : activePlugins) {
            log.info("Running onIndex for plugin: {}", plugin.id());
            plugin.onIndex(project, graph, config);
        }

        // Stage 3: Fixpoint Graph Expander
        log.info("Stage 3: Computing reachable slice from {} cutpoint(s)", config.resolvedCutpoints().size());
        KeepSet keepSet = slicingEngine.computeSlice(project, graph, config, activePlugins);

        if (dryRun) {
            String report = reportGenerator.generate(project, graph, keepSet, config, VerificationResult.skipped());
            return new SliceResult(project, graph, keepSet, VerificationResult.skipped(), report, null);
        }

        // Stage 4: Pruner & Project Emitter
        Path outputDir = Path.of(config.getProject().getOutput()).toAbsolutePath().normalize();
        log.info("Stage 4: Pruning and emitting sliced project to {}", outputDir);
        sourcePruner.pruneAndEmit(project, graph, keepSet, config, outputDir);

        ResourceStrategy resourceStrategy = resolveResourceStrategy(config.getResources().resolvedStrategy());
        resourceStrategy.emitResources(project, graph, keepSet, config, outputDir);

        // Stage 5: Verifier & Reporter
        Path reportPath = outputDir.resolve("slice-report.md");
        try {
            Files.deleteIfExists(reportPath);
        } catch (IOException ignored) {
        }

        VerificationResult verification = VerificationResult.skipped();
        if (config.getVerification().isCompileOutput()) {
            log.info("Stage 5: Verifying sliced project compilation");
            verification = adapter.compile(outputDir, config);
            if (!verification.success()) {
                log.warn("Sliced project failed compilation (exit {}). See slice-report.md for details.", verification.exitCode());
            } else {
                log.info("Sliced project compiled cleanly!");
            }
        }

        String report = reportGenerator.generate(project, graph, keepSet, config, verification);
        Path writtenReportPath = null;
        if (config.getVerification().isGenerateReport()) {
            writtenReportPath = reportPath;
            try {
                Files.writeString(writtenReportPath, report, StandardCharsets.UTF_8);
            } catch (IOException e) {
                log.warn("Failed to write slice-report.md: {}", e.getMessage());
            }
        }

        return new SliceResult(project, graph, keepSet, verification, report, writtenReportPath);
    }

    public String explain(SlicerConfig config, String targetFqn) {
        SliceResult result = execute(config, true);
        return reportGenerator.explainTarget(targetFqn, result.graph(), result.keepSet());
    }

    private BuildToolAdapter resolveBuildAdapter(Path sourceDir, SlicerConfig.BuildToolType requested) {
        if (requested != SlicerConfig.BuildToolType.AUTO) {
            return buildAdapters.stream()
                    .filter(a -> a.toolType() == requested)
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("No build adapter registered for " + requested));
        }
        return buildAdapters.stream()
                .filter(a -> a.supports(sourceDir))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Could not detect Maven or Gradle project at " + sourceDir));
    }

    private ResourceStrategy resolveResourceStrategy(SlicerConfig.ResourceStrategyType type) {
        return resourceStrategies.stream()
                .filter(s -> s.supports(type))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No resource strategy registered for " + type));
    }

    public record SliceResult(
            ProjectModel project,
            ProgramGraph graph,
            KeepSet keepSet,
            VerificationResult verification,
            String reportMarkdown,
            Path reportPath
    ) {}
}
