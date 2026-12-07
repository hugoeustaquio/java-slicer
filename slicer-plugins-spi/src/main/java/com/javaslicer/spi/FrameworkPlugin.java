package com.javaslicer.spi;

import com.javaslicer.config.SlicerConfig;
import com.javaslicer.model.GraphNode;
import com.javaslicer.model.KeepSet;
import com.javaslicer.model.ProgramGraph;

import java.util.Set;

public interface FrameworkPlugin {
    String id();

    boolean isEnabled(SlicerConfig config);

    default void onIndex(ProjectModel project, ProgramGraph graph, SlicerConfig config) {}

    default void provideSeedNodes(ProgramGraph graph, SlicerConfig config, Worklist worklist) {}

    default void onNodeReachable(GraphNode node, ProgramGraph graph, SlicerConfig config, Worklist worklist) {}

    default Set<String> claimRuntimeDependencies(KeepSet keepSet, ProjectModel project, ProgramGraph graph, SlicerConfig config) {
        return Set.of();
    }
}
