package com.javaslicer.spi;

import com.javaslicer.config.SlicerConfig;
import com.javaslicer.model.KeepSet;
import com.javaslicer.model.ProgramGraph;

import java.nio.file.Path;

public interface ResourceStrategy {
    boolean supports(SlicerConfig.ResourceStrategyType type);

    void emitResources(ProjectModel project, ProgramGraph graph, KeepSet keepSet, SlicerConfig config, Path outputDir);
}
