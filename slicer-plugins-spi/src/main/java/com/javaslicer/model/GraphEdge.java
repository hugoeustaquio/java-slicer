package com.javaslicer.model;

public record GraphEdge(
        NodeId source,
        NodeId target,
        EdgeType type,
        String detail
) {
    public GraphEdge(NodeId source, NodeId target, EdgeType type) {
        this(source, target, type, "");
    }
}
