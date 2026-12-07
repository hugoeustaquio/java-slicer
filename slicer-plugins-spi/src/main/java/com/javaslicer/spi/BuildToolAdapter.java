package com.javaslicer.spi;

import com.javaslicer.config.SlicerConfig;

import java.nio.file.Path;

public interface BuildToolAdapter {
    SlicerConfig.BuildToolType toolType();

    boolean supports(Path projectRoot);

    ProjectModel loadProject(Path projectRoot, SlicerConfig config);

    VerificationResult compile(Path projectRoot, SlicerConfig config);
}
