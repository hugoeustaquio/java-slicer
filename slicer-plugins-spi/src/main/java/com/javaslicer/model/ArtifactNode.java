package com.javaslicer.model;

import java.nio.file.Path;

public record ArtifactNode(
        String groupId,
        String artifactId,
        String version,
        String scope,
        Path jarPath
) implements GraphNode {

    public String coordinates() {
        return groupId + ":" + artifactId + (version != null && !version.isBlank() ? ":" + version : "");
    }

    public String groupAndArtifact() {
        return groupId + ":" + artifactId;
    }

    @Override
    public NodeId id() {
        return NodeId.artifact(groupAndArtifact());
    }
}
