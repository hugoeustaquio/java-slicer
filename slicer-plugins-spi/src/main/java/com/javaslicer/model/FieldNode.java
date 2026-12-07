package com.javaslicer.model;

import java.util.List;

public record FieldNode(
        String ownerFqn,
        String name,
        String descriptor,
        String typeFqn,
        String genericSignature,
        int accessFlags,
        List<AnnotationInfo> annotations
) implements GraphNode {

    public static final int ACC_STATIC = 0x0008;
    public static final int ACC_FINAL = 0x0010;
    public static final int ACC_SYNTHETIC = 0x1000;

    @Override
    public NodeId id() {
        return NodeId.field(ownerFqn, name);
    }

    public boolean isStatic() {
        return (accessFlags & ACC_STATIC) != 0;
    }

    public boolean isFinal() {
        return (accessFlags & ACC_FINAL) != 0;
    }

    public boolean isSynthetic() {
        return (accessFlags & ACC_SYNTHETIC) != 0;
    }

    public boolean hasAnnotation(String annotationFqn) {
        return annotations.stream().anyMatch(a -> a.typeFqn().equals(annotationFqn));
    }

    public AnnotationInfo getAnnotation(String annotationFqn) {
        return annotations.stream()
                .filter(a -> a.typeFqn().equals(annotationFqn))
                .findFirst()
                .orElse(null);
    }
}
