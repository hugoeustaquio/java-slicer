package com.javaslicer.model;

import java.util.Objects;

public record NodeId(NodeKind kind, String key) {
    public NodeId {
        Objects.requireNonNull(kind, "kind must not be null");
        Objects.requireNonNull(key, "key must not be null");
    }

    public static NodeId module(String id) {
        return new NodeId(NodeKind.MODULE, id);
    }

    public static NodeId type(String fqn) {
        return new NodeId(NodeKind.TYPE, fqn);
    }

    public static NodeId method(String ownerFqn, String name, String descriptor) {
        return new NodeId(NodeKind.METHOD, ownerFqn + "#" + name + descriptor);
    }

    public static NodeId field(String ownerFqn, String name) {
        return new NodeId(NodeKind.FIELD, ownerFqn + "#" + name);
    }

    public static NodeId resource(String moduleId, String relativePath) {
        return new NodeId(NodeKind.RESOURCE, moduleId + ":" + relativePath);
    }

    public static NodeId artifact(String coordinates) {
        return new NodeId(NodeKind.ARTIFACT, coordinates);
    }

    @Override
    public String toString() {
        return kind + ":" + key;
    }
}
