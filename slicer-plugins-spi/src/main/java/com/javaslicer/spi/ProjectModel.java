package com.javaslicer.spi;

import com.javaslicer.config.SlicerConfig;
import com.javaslicer.model.ArtifactNode;

import java.nio.file.Path;
import java.util.List;

public record ProjectModel(
        Path rootDir,
        SlicerConfig.BuildToolType buildTool,
        List<ModuleModel> modules,
        List<ArtifactNode> resolvedArtifacts
) {
    public record ModuleModel(
            String moduleId,
            String name,
            Path rootDir,
            Path buildFile,
            List<Path> sourceDirs,
            List<Path> resourceDirs,
            Path classesDir,
            String parentModuleId,
            List<DeclaredDependency> declaredDependencies
    ) {}

    public record DeclaredDependency(
            String groupId,
            String artifactId,
            String version,
            String scope,
            boolean projectModule
    ) {
        public String groupAndArtifact() {
            return groupId + ":" + artifactId;
        }
    }
}
