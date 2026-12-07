package com.javaslicer.model;

import java.nio.file.Path;

public record ResourceNode(
        String moduleId,
        String relativePath,
        Path absolutePath
) implements GraphNode {
    @Override
    public NodeId id() {
        return NodeId.resource(moduleId, relativePath);
    }
}
