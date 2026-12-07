package com.javaslicer.cli;

import com.javaslicer.build.GradleBuildAdapter;
import com.javaslicer.build.MavenBuildAdapter;
import com.javaslicer.core.SlicePipeline;
import com.javaslicer.index.AsmBytecodeIndexer;
import com.javaslicer.plugins.spring.SpringCommonExtrasPlugin;
import com.javaslicer.plugins.spring.SpringCorePlugin;
import com.javaslicer.plugins.spring.SpringJpaPlugin;
import com.javaslicer.plugins.spring.SpringMvcPlugin;
import com.javaslicer.prune.CopyAllResourceStrategy;
import com.javaslicer.prune.OpenRewriteSourcePruner;

import java.util.List;

public final class PipelineFactory {

    private PipelineFactory() {}

    public static SlicePipeline createDefaultPipeline() {
        return new SlicePipeline(
                List.of(new MavenBuildAdapter(), new GradleBuildAdapter()),
                new AsmBytecodeIndexer(),
                List.of(
                        new SpringCorePlugin(),
                        new SpringMvcPlugin(),
                        new SpringJpaPlugin(),
                        new SpringCommonExtrasPlugin()
                ),
                new OpenRewriteSourcePruner(),
                List.of(new CopyAllResourceStrategy())
        );
    }
}
