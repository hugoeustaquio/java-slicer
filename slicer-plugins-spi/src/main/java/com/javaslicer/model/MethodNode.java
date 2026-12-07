package com.javaslicer.model;

import java.util.List;
import java.util.Map;

public record MethodNode(
        String ownerFqn,
        String name,
        String descriptor,
        List<String> parameterTypes,
        String returnType,
        String genericSignature,
        int accessFlags,
        List<String> exceptions,
        List<AnnotationInfo> annotations,
        Map<Integer, List<AnnotationInfo>> parameterAnnotations,
        Map<Integer, String> exclusiveParamFieldAssignments
) implements GraphNode {

    public static final int ACC_STATIC = 0x0008;
    public static final int ACC_BRIDGE = 0x0040;
    public static final int ACC_ABSTRACT = 0x0400;
    public static final int ACC_SYNTHETIC = 0x1000;

    @Override
    public NodeId id() {
        return NodeId.method(ownerFqn, name, descriptor);
    }

    public boolean isConstructor() {
        return "<init>".equals(name);
    }

    public boolean isStaticInitializer() {
        return "<clinit>".equals(name);
    }

    public boolean isStatic() {
        return (accessFlags & ACC_STATIC) != 0;
    }

    public boolean isAbstract() {
        return (accessFlags & ACC_ABSTRACT) != 0;
    }

    public boolean isSynthetic() {
        return (accessFlags & ACC_SYNTHETIC) != 0;
    }

    public boolean isBridge() {
        return (accessFlags & ACC_BRIDGE) != 0;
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

    public String readableSignature() {
        return ownerFqn + "#" + name + "(" + String.join(", ", parameterTypes) + ")";
    }
}
