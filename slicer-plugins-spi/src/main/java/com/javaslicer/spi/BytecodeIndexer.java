package com.javaslicer.spi;

import com.javaslicer.model.ProgramGraph;

public interface BytecodeIndexer {
    void index(ProjectModel project, ProgramGraph graph);
}
