package com.javaslicer.model;

import java.nio.file.Path;
import java.util.List;

public record TypeNode(
        String fqn,
        String internalName,
        Origin origin,
        String moduleId,
        Path sourceFile,
        String superClassFqn,
        List<String> interfaceFqns,
        String enclosingClassFqn,
        int accessFlags,
        String genericSignature,
        List<AnnotationInfo> annotations,
        String artifactCoordinates
) implements GraphNode {

    public enum Origin {
        PROJECT,
        EXTERNAL
    }

    public static final int ACC_INTERFACE = 0x0200;
    public static final int ACC_ABSTRACT = 0x0400;
    public static final int ACC_ANNOTATION = 0x2000;
    public static final int ACC_ENUM = 0x4000;
    public static final int ACC_RECORD = 0x10000;

    @Override
    public NodeId id() {
        return NodeId.type(fqn);
    }

    public boolean isProjectType() {
        return origin == Origin.PROJECT;
    }

    public boolean isInterface() {
        return (accessFlags & ACC_INTERFACE) != 0;
    }

    public boolean isAbstract() {
        return (accessFlags & ACC_ABSTRACT) != 0;
    }

    public boolean isEnum() {
        return (accessFlags & ACC_ENUM) != 0;
    }

    public boolean isAnnotation() {
        return (accessFlags & ACC_ANNOTATION) != 0;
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

    public String simpleName() {
        int dollar = fqn.lastIndexOf('$');
        int dot = fqn.lastIndexOf('.');
        int idx = Math.max(dollar, dot);
        return idx >= 0 ? fqn.substring(idx + 1) : fqn;
    }

    public String packageName() {
        int dot = fqn.lastIndexOf('.');
        return dot >= 0 ? fqn.substring(0, dot) : "";
    }
}
