package com.javaslicer.plugins.spring;

import com.javaslicer.config.SlicerConfig;
import com.javaslicer.model.*;
import com.javaslicer.spi.FrameworkPlugin;
import com.javaslicer.spi.ProjectModel;
import com.javaslicer.spi.Worklist;

import java.util.*;

/**
 * Resolves Spring MVC implicit hooks: {@code @InitBinder}, {@code @ModelAttribute},
 * {@code @ExceptionHandler}, {@code @ControllerAdvice}, {@code WebMvcConfigurer},
 * {@code Formatter<T>}, {@code Converter<S,T>}, and {@code Filter}/{@code HandlerInterceptor}.
 */
public final class SpringMvcPlugin implements FrameworkPlugin {

    private static final String FORMATTER = "org.springframework.format.Formatter";
    private static final String CONVERTER = "org.springframework.core.convert.converter.Converter";
    private static final String WEB_MVC_CONFIGURER = "org.springframework.web.servlet.config.annotation.WebMvcConfigurer";
    private static final String HANDLER_INTERCEPTOR = "org.springframework.web.servlet.HandlerInterceptor";
    private static final String SERVLET_FILTER = "jakarta.servlet.Filter";
    private static final String JAVAX_FILTER = "javax.servlet.Filter";

    private final List<TypeNode> globalWebBeans = new ArrayList<>();
    private final Map<String, List<TypeNode>> formattersByTargetType = new HashMap<>();

    @Override
    public String id() {
        return "spring-mvc";
    }

    @Override
    public boolean isEnabled(SlicerConfig config) {
        return config.getFrameworks().getSpring().isEnabled();
    }

    @Override
    public void onIndex(ProjectModel project, ProgramGraph graph, SlicerConfig config) {
        globalWebBeans.clear();
        formattersByTargetType.clear();

        for (TypeNode type : graph.allProjectTypes()) {
            if (type.hasAnnotation(SpringAnnotations.CONTROLLER_ADVICE)
                    || type.hasAnnotation(SpringAnnotations.REST_CONTROLLER_ADVICE)
                    || graph.isSubtypeOf(type.fqn(), WEB_MVC_CONFIGURER)
                    || graph.isSubtypeOf(type.fqn(), HANDLER_INTERCEPTOR)
                    || graph.isSubtypeOf(type.fqn(), SERVLET_FILTER)
                    || graph.isSubtypeOf(type.fqn(), JAVAX_FILTER)) {
                globalWebBeans.add(type);
            }

            if (graph.isSubtypeOf(type.fqn(), FORMATTER) || graph.isSubtypeOf(type.fqn(), CONVERTER)) {
                for (String targetType : extractGenericTypeArgs(type.genericSignature())) {
                    formattersByTargetType.computeIfAbsent(targetType, k -> new ArrayList<>()).add(type);
                }
            }
        }
    }

    @Override
    public void onNodeReachable(GraphNode node, ProgramGraph graph, SlicerConfig config, Worklist worklist) {
        if (node instanceof MethodNode method) {
            if (isRequestMapping(method)) {
                graph.getType(method.ownerFqn()).ifPresent(owner -> {
                    retainControllerHooks(owner, graph, worklist);
                    if (config.getFrameworks().getSpring().isKeepGlobalWebComponents()) {
                        retainGlobalWebComponents(owner.id(), graph, worklist);
                    }
                });
            }
        } else if (node instanceof TypeNode type && type.isProjectType()) {
            if (type.hasAnnotation(SpringAnnotations.CONTROLLER) || type.hasAnnotation(SpringAnnotations.REST_CONTROLLER)) {
                retainControllerHooks(type, graph, worklist);
                if (config.getFrameworks().getSpring().isKeepGlobalWebComponents()) {
                    retainGlobalWebComponents(type.id(), graph, worklist);
                }
            }
            // If any domain type T is reachable, keep Formatter<T> / Converter<*, T> beans (e.g. PetTypeFormatter)
            if (config.getFrameworks().getSpring().isKeepGlobalWebComponents()) {
                for (TypeNode formatter : formattersByTargetType.getOrDefault(type.fqn(), List.of())) {
                    worklist.markReachable(formatter.id(), type.id(), EdgeType.MVC_LIFECYCLE_HOOK,
                            "Spring MVC Formatter/Converter for " + type.simpleName());
                }
            }
        }
    }

    private void retainControllerHooks(TypeNode controller, ProgramGraph graph, Worklist worklist) {
        List<String> hierarchy = new ArrayList<>();
        hierarchy.add(controller.fqn());
        hierarchy.addAll(graph.getAllSupertypes(controller.fqn()));

        for (String ownerFqn : hierarchy) {
            for (MethodNode m : graph.getMethodsOf(ownerFqn)) {
                if (m.hasAnnotation(SpringAnnotations.INIT_BINDER)
                        || m.hasAnnotation(SpringAnnotations.MODEL_ATTRIBUTE)
                        || m.hasAnnotation(SpringAnnotations.EXCEPTION_HANDLER)) {
                    worklist.markReachable(m.id(), controller.id(), EdgeType.MVC_LIFECYCLE_HOOK,
                            "Spring MVC controller hook");
                }
            }
        }
    }

    private void retainGlobalWebComponents(NodeId trigger, ProgramGraph graph, Worklist worklist) {
        for (TypeNode webBean : globalWebBeans) {
            worklist.markReachable(webBean.id(), trigger, EdgeType.MVC_LIFECYCLE_HOOK, "global Spring MVC component");
            if (webBean.hasAnnotation(SpringAnnotations.CONFIGURATION)) {
                for (MethodNode m : graph.getMethodsOf(webBean.fqn())) {
                    if (m.hasAnnotation(SpringAnnotations.BEAN)) {
                        worklist.markReachable(m.id(), webBean.id(), EdgeType.MVC_LIFECYCLE_HOOK, "WebMvcConfigurer @Bean");
                    }
                }
            }
        }
    }

    @Override
    public Set<String> claimRuntimeDependencies(KeepSet keepSet, ProjectModel project, ProgramGraph graph, SlicerConfig config) {
        boolean hasController = keepSet.keptProjectTypeFqns(graph).stream()
                .map(graph::getType)
                .flatMap(Optional::stream)
                .anyMatch(t -> t.hasAnnotation(SpringAnnotations.CONTROLLER) || t.hasAnnotation(SpringAnnotations.REST_CONTROLLER));
        if (!hasController) {
            return Set.of();
        }
        return Set.of(
                "org.springframework.boot:spring-boot-starter-web",
                "org.springframework.boot:spring-boot-starter-thymeleaf"
        );
    }

    private static boolean isRequestMapping(MethodNode method) {
        for (String ann : SpringAnnotations.REQUEST_MAPPINGS) {
            if (method.hasAnnotation(ann)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> extractGenericTypeArgs(String signature) {
        if (signature == null || signature.isBlank()) {
            return List.of();
        }
        List<String> args = new ArrayList<>();
        int idx = 0;
        while ((idx = signature.indexOf('<', idx)) >= 0) {
            int end = signature.indexOf('>', idx);
            if (end < 0) break;
            String inside = signature.substring(idx + 1, end);
            int pos = 0;
            while (pos < inside.length()) {
                int l = inside.indexOf('L', pos);
                if (l < 0) break;
                int semi = inside.indexOf(';', l);
                if (semi < 0) break;
                String raw = inside.substring(l + 1, semi);
                int nested = raw.indexOf('<');
                if (nested >= 0) {
                    raw = raw.substring(0, nested);
                }
                args.add(raw.replace('/', '.'));
                pos = semi + 1;
            }
            idx = end + 1;
        }
        return args;
    }
}
