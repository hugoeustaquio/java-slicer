package com.javaslicer.model;

public sealed interface GraphNode
        permits ModuleNode, TypeNode, MethodNode, FieldNode, ResourceNode, ArtifactNode {
    NodeId id();
}
