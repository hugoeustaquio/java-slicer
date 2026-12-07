package com.javaslicer.core;

import com.javaslicer.config.SlicerConfig;
import com.javaslicer.model.*;
import com.javaslicer.spi.ProjectModel;
import com.javaslicer.spi.VerificationResult;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Generates {@code slice-report.md} containing metrics, verification results, provenance traces, and warnings.
 */
public final class SliceReportGenerator {

    public String generate(
            ProjectModel project,
            ProgramGraph graph,
            KeepSet keepSet,
            SlicerConfig config,
            VerificationResult verification
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append("# Java Slicer Report\n\n");

        // 1. Cutpoints
        sb.append("## Cutpoints\n\n");
        for (String cp : config.resolvedCutpoints()) {
            sb.append("- `").append(cp).append("`\n");
        }
        sb.append("\n");

        // 2. Summary Metrics
        List<TypeNode> allProjectTypes = graph.allProjectTypes();
        Set<String> keptTypes = keepSet.keptProjectTypeFqns(graph);
        long totalMethods = graph.allMethods().stream().filter(m -> !m.isSynthetic() && !m.isBridge()).count();
        long keptMethods = keepSet.allNodes().stream()
                .filter(id -> id.kind() == NodeKind.METHOD)
                .map(graph::getNode)
                .flatMap(Optional::stream)
                .filter(MethodNode.class::isInstance)
                .map(MethodNode.class::cast)
                .filter(m -> !m.isSynthetic() && !m.isBridge())
                .count();
        Set<String> keptModules = keepSet.keptModuleIds(graph);

        sb.append("## Summary Metrics\n\n");
        sb.append("| Metric | Original | Sliced | Reduction |\n");
        sb.append("| :--- | ---: | ---: | ---: |\n");
        sb.append(metricRow("Modules", project.modules().size(), keptModules.size()));
        sb.append(metricRow("Project Types", allProjectTypes.size(), keptTypes.size()));
        sb.append(metricRow("Methods", totalMethods, keptMethods));
        sb.append(metricRow("Pruned Constructor Params", 0,
                keepSet.allPrunedConstructorParams().values().stream().mapToInt(Set::size).sum()));
        sb.append("\n");

        // 3. Verification
        sb.append("## Compilation Verification\n\n");
        if (verification != null) {
            sb.append("- **Status:** ").append(verification.success() ? "PASSED" : "FAILED").append("\n");
            sb.append("- **Command:** `").append(verification.command()).append("`\n");
            sb.append("- **Exit Code:** `").append(verification.exitCode()).append("`\n");
            if (!verification.success() && verification.output() != null && !verification.output().isBlank()) {
                sb.append("\n```text\n").append(truncate(verification.output(), 4000)).append("\n```\n");
            }
        }
        sb.append("\n");

        // 4. Retained Types & Provenance
        sb.append("## Retained Project Types & Provenance\n\n");
        List<String> sortedKeptTypes = keptTypes.stream().sorted().toList();
        for (String fqn : sortedKeptTypes) {
            List<GraphEdge> trace = keepSet.traceToSeed(NodeId.type(fqn));
            sb.append("- `").append(fqn).append("`");
            if (!trace.isEmpty()) {
                sb.append(" — ").append(formatTrace(trace));
            }
            sb.append("\n");
        }
        sb.append("\n");

        // 5. Claimed Runtime Dependencies
        if (!keepSet.getClaimedRuntimeDependencies().isEmpty()) {
            sb.append("## Claimed Runtime Dependencies\n\n");
            for (String dep : keepSet.getClaimedRuntimeDependencies()) {
                sb.append("- `").append(dep).append("`\n");
            }
            sb.append("\n");
        }

        // 6. Warnings
        if (!keepSet.getWarnings().isEmpty()) {
            sb.append("## Warnings & Ambiguities\n\n");
            for (String w : keepSet.getWarnings()) {
                sb.append("- ").append(w).append("\n");
            }
            sb.append("\n");
        }

        return sb.toString();
    }

    public String explainTarget(String targetFqn, ProgramGraph graph, KeepSet keepSet) {
        NodeId typeId = NodeId.type(targetFqn);
        if (!keepSet.contains(typeId)) {
            return "Target `" + targetFqn + "` is NOT included in the slice.";
        }
        List<GraphEdge> trace = keepSet.traceToSeed(typeId);
        if (trace.isEmpty()) {
            return "Target `" + targetFqn + "` is included (no provenance path recorded).";
        }
        return "Target `" + targetFqn + "` is included via:\n  " + formatTrace(trace);
    }

    private String formatTrace(List<GraphEdge> trace) {
        return trace.stream()
                .map(e -> {
                    String src = e.source() == null ? "ROOT" : shortKey(e.source());
                    String dst = shortKey(e.target());
                    String extra = (e.detail() != null && !e.detail().isBlank()) ? "(" + e.detail() + ")" : "";
                    return src + " --[" + e.type() + extra + "]--> " + dst;
                })
                .collect(Collectors.joining(" | "));
    }

    private String shortKey(NodeId id) {
        String key = id.key();
        int paren = key.indexOf('(');
        if (paren > 0) {
            key = key.substring(0, paren) + "(...)";
        }
        return key;
    }

    private String metricRow(String label, long original, long sliced) {
        String reduction = original > 0
                ? String.format(Locale.US, "%.1f%%", ((original - sliced) * 100.0) / original)
                : "n/a";
        return "| " + label + " | " + original + " | " + sliced + " | " + reduction + " |\n";
    }

    private String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(s.length() - max);
    }
}
