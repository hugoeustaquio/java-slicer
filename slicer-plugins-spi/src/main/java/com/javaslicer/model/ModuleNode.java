package com.javaslicer.model;

import java.nio.file.Path;
import java.util.List;

public record ModuleNode(
        String moduleId,
        String name,
        Path rootDir,
        Path buildFile,
        List<Path> sourceDirs,
        List<Path> resourceDirs,
        Path classesDir,
        String parentModuleId
) implements GraphNode {
    @Override
    public NodeId id() {
        return NodeId.module(moduleId);
    }
}
