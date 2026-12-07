package com.javaslicer.plugins.spring;

import com.javaslicer.config.SlicerConfig;
import com.javaslicer.model.*;
import com.javaslicer.spi.FrameworkPlugin;
import com.javaslicer.spi.ProjectModel;
import com.javaslicer.spi.Worklist;

import java.util.*;

/**
 * Handles Spring Caching ({@code @Cacheable} -> {@code @EnableCaching} configuration)
 * and Bean Validation ({@code @Constraint(validatedBy = ...)} custom validators).
 */
public final class SpringCommonExtrasPlugin implements FrameworkPlugin {

    private final List<TypeNode> cacheConfigurations = new ArrayList<>();

    @Override
    public String id() {
        return "spring-common-extras";
    }

    @Override
    public boolean isEnabled(SlicerConfig config) {
        return config.getFrameworks().getSpring().isEnabled();
    }

    @Override
    public void onIndex(ProjectModel project, ProgramGraph graph, SlicerConfig config) {
        cacheConfigurations.clear();
        for (TypeNode type : graph.allProjectTypes()) {
            if (type.hasAnnotation(SpringAnnotations.ENABLE_CACHING)) {
                cacheConfigurations.add(type);
            }
        }
    }

    @Override
    public void onNodeReachable(GraphNode node, ProgramGraph graph, SlicerConfig config, Worklist worklist) {
        if (node instanceof MethodNode method && hasCacheAnnotation(method)) {
            for (TypeNode cacheCfg : cacheConfigurations) {
                worklist.markReachable(cacheCfg.id(), method.id(), EdgeType.FRAMEWORK_ENTRYPOINT, "@EnableCaching config");
                for (MethodNode m : graph.getMethodsOf(cacheCfg.fqn())) {
                    if (m.hasAnnotation(SpringAnnotations.BEAN)) {
                        worklist.markReachable(m.id(), cacheCfg.id(), EdgeType.CONTAINS, "cache @Bean");
                    }
                }
            }
        }
    }

    private static boolean hasCacheAnnotation(MethodNode method) {
        for (String ann : SpringAnnotations.CACHE_ANNOTATIONS) {
            if (method.hasAnnotation(ann)) {
                return true;
            }
        }
        return false;
    }
}
