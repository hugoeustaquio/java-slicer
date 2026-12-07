package com.javaslicer.plugins.spring;

import com.javaslicer.config.SlicerConfig;
import com.javaslicer.model.*;
import com.javaslicer.spi.FrameworkPlugin;
import com.javaslicer.spi.ProjectModel;
import com.javaslicer.spi.Worklist;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

/**
 * Resolves Spring Core & DI wiring: {@code @SpringBootApplication} bootstrap, stereotype beans,
 * {@code @Configuration}/{@code @Bean} factories, {@code @Autowired}/constructor injection,
 * {@code @Qualifier}, {@code @Primary}, {@code @Profile}, and lifecycle hooks.
 */
public final class SpringCorePlugin implements FrameworkPlugin {
    private static final Logger log = LoggerFactory.getLogger(SpringCorePlugin.class);

    private final List<BeanDefinition> beanRegistry = new ArrayList<>();

    @Override
    public String id() {
        return "spring-core";
    }

    @Override
    public boolean isEnabled(SlicerConfig config) {
        return config.getFrameworks().getSpring().isEnabled();
    }

    @Override
    public void onIndex(ProjectModel project, ProgramGraph graph, SlicerConfig config) {
        beanRegistry.clear();
        for (TypeNode type : graph.allProjectTypes()) {
            if (isStereotypeBean(type)) {
                beanRegistry.add(new BeanDefinition(
                        type.fqn(),
                        type.id(),
                        extractBeanName(type),
                        type.hasAnnotation(SpringAnnotations.PRIMARY),
                        extractProfiles(type.annotations()),
                        null
                ));
            }
            if (type.hasAnnotation(SpringAnnotations.CONFIGURATION) || type.hasAnnotation(SpringAnnotations.SPRING_BOOT_APP)) {
                for (MethodNode method : graph.getMethodsOf(type.fqn())) {
                    if (method.hasAnnotation(SpringAnnotations.BEAN)) {
                        beanRegistry.add(new BeanDefinition(
                                method.returnType(),
                                method.id(),
                                method.name(),
                                method.hasAnnotation(SpringAnnotations.PRIMARY),
                                extractProfiles(method.annotations()),
                                type.id()
                        ));
                    }
                }
            }
        }
        log.info("Indexed {} Spring bean definitions", beanRegistry.size());
    }

    @Override
    public void provideSeedNodes(ProgramGraph graph, SlicerConfig config, Worklist worklist) {
        if (!config.getFrameworks().getSpring().isKeepEntrypoint()) {
            return;
        }
        for (TypeNode type : graph.getTypesWithAnnotation(SpringAnnotations.SPRING_BOOT_APP)) {
            worklist.markReachable(type.id(), null, EdgeType.FRAMEWORK_ENTRYPOINT, "@SpringBootApplication");
            for (MethodNode m : graph.getMethodsOf(type.fqn())) {
                if ("main".equals(m.name()) && m.isStatic()) {
                    worklist.markReachable(m.id(), type.id(), EdgeType.FRAMEWORK_ENTRYPOINT, "Spring Boot main");
                }
            }
        }
    }

    @Override
    public void onNodeReachable(GraphNode node, ProgramGraph graph, SlicerConfig config, Worklist worklist) {
        if (node instanceof TypeNode type && type.isProjectType()) {
            handleReachableType(type, graph, config, worklist);
        } else if (node instanceof FieldNode field) {
            handleReachableField(field, graph, config, worklist);
        } else if (node instanceof MethodNode method) {
            handleReachableMethod(method, graph, config, worklist);
        }
    }

    private void handleReachableType(TypeNode type, ProgramGraph graph, SlicerConfig config, Worklist worklist) {
        // Keep @PostConstruct / @PreDestroy lifecycle hooks on kept beans
        if (isStereotypeBean(type)) {
            for (MethodNode m : graph.getMethodsOf(type.fqn())) {
                for (String ann : SpringAnnotations.LIFECYCLE_ANNOTATIONS) {
                    if (m.hasAnnotation(ann)) {
                        worklist.markReachable(m.id(), type.id(), EdgeType.STRUCTURAL_ANCHOR, ann);
                    }
                }
            }
        }

        // If an interface or abstract type is reached, resolve matching Spring bean implementations
        if (type.isInterface() || type.isAbstract()) {
            // Skip Spring Data repositories (handled by SpringJpaPlugin; they have no Java impl)
            if (isSpringDataRepository(type, graph)) {
                return;
            }
            resolveAndMarkBeans(type.fqn(), null, type.id(), graph, config, worklist);
        }
    }

    private void handleReachableField(FieldNode field, ProgramGraph graph, SlicerConfig config, Worklist worklist) {
        if (!hasInjectionAnnotation(field.annotations())) {
            return;
        }
        String qualifier = extractQualifier(field.annotations());
        String targetType = unwrapCollectionType(field.typeFqn(), field.genericSignature());
        resolveAndMarkBeans(targetType, qualifier, field.id(), graph, config, worklist);
    }

    private void handleReachableMethod(MethodNode method, ProgramGraph graph, SlicerConfig config, Worklist worklist) {
        Optional<TypeNode> ownerOpt = graph.getType(method.ownerFqn());
        if (ownerOpt.isEmpty() || !ownerOpt.get().isProjectType()) {
            return;
        }
        TypeNode owner = ownerOpt.get();

        boolean isInjectableMethod = hasInjectionAnnotation(method.annotations())
                || method.hasAnnotation(SpringAnnotations.BEAN)
                || (method.isConstructor() && isStereotypeBean(owner));
        if (!isInjectableMethod) {
            return;
        }

        // If constructor parameter pruning is enabled, skip parameters whose exclusively-assigned field is not yet kept
        boolean deferExclusive = method.isConstructor()
                && config.getSlicing().resolvedGranularity() == SlicerConfig.Granularity.METHOD
                && config.getSlicing().isPruneConstructorParams();

        for (int i = 0; i < method.parameterTypes().size(); i++) {
            if (deferExclusive && method.exclusiveParamFieldAssignments().containsKey(i)) {
                String assignedField = method.exclusiveParamFieldAssignments().get(i);
                if (!worklist.isReachable(NodeId.field(method.ownerFqn(), assignedField))) {
                    continue;
                }
            }
            String paramType = stripArray(method.parameterTypes().get(i));
            List<AnnotationInfo> pAnns = method.parameterAnnotations().getOrDefault(i, List.of());
            String qualifier = extractQualifier(pAnns);
            resolveAndMarkBeans(paramType, qualifier, method.id(), graph, config, worklist);
        }
    }

    private void resolveAndMarkBeans(
            String requiredTypeFqn,
            String qualifier,
            NodeId sourceNode,
            ProgramGraph graph,
            SlicerConfig config,
            Worklist worklist
    ) {
        if (requiredTypeFqn == null || requiredTypeFqn.startsWith("java.")) {
            return;
        }

        List<BeanDefinition> candidates = beanRegistry.stream()
                .filter(b -> graph.isSubtypeOf(b.beanTypeFqn(), requiredTypeFqn))
                .toList();
        if (candidates.isEmpty()) {
            return;
        }

        // 1. Narrow by @Qualifier
        if (qualifier != null && !qualifier.isBlank()) {
            List<BeanDefinition> qualified = candidates.stream()
                    .filter(b -> qualifier.equals(b.beanName()))
                    .toList();
            if (!qualified.isEmpty()) {
                candidates = qualified;
            }
        }

        // 2. Narrow by active @Profile
        List<String> activeProfiles = config.getFrameworks().getSpring().getProfiles();
        List<BeanDefinition> profileMatched = candidates.stream()
                .filter(b -> matchesActiveProfiles(b.profiles(), activeProfiles))
                .toList();
        if (!profileMatched.isEmpty()) {
            candidates = profileMatched;
        }

        // 3. Narrow by @Primary if ambiguous
        if (candidates.size() > 1) {
            List<BeanDefinition> primaries = candidates.stream().filter(BeanDefinition::primary).toList();
            if (primaries.size() == 1) {
                candidates = primaries;
            }
        }

        if (candidates.size() > 1) {
            if (config.getSlicing().resolvedAmbiguityPolicy() == SlicerConfig.AmbiguityPolicy.FAIL) {
                throw new IllegalStateException("Ambiguous Spring DI injection for " + requiredTypeFqn
                        + ": " + candidates.stream().map(BeanDefinition::beanTypeFqn).toList());
            }
            worklist.addWarning("Multiple Spring bean candidates for " + requiredTypeFqn + ": "
                    + candidates.stream().map(BeanDefinition::beanTypeFqn).toList());
        }

        for (BeanDefinition bean : candidates) {
            worklist.markReachable(bean.definitionNodeId(), sourceNode, EdgeType.DI_INJECTS,
                    "Spring bean for " + requiredTypeFqn);
            if (bean.configClassId() != null) {
                worklist.markReachable(bean.configClassId(), bean.definitionNodeId(), EdgeType.CONTAINS,
                        "@Configuration declaring @Bean");
            }
        }
    }

    @Override
    public Set<String> claimRuntimeDependencies(KeepSet keepSet, ProjectModel project, ProgramGraph graph, SlicerConfig config) {
        return Set.of(
                "org.springframework.boot:spring-boot-starter",
                "org.springframework.boot:spring-boot-autoconfigure"
        );
    }

    static boolean isStereotypeBean(TypeNode type) {
        for (String ann : SpringAnnotations.STEREOTYPES) {
            if (type.hasAnnotation(ann)) {
                return true;
            }
        }
        return type.hasAnnotation(SpringAnnotations.SPRING_BOOT_APP);
    }

    private static boolean hasInjectionAnnotation(List<AnnotationInfo> annotations) {
        for (AnnotationInfo ann : annotations) {
            if (SpringAnnotations.INJECTION_ANNOTATIONS.contains(ann.typeFqn())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSpringDataRepository(TypeNode type, ProgramGraph graph) {
        for (String supertype : graph.getAllSupertypes(type.fqn())) {
            if (SpringAnnotations.SPRING_DATA_REPOSITORIES.contains(supertype)) {
                return true;
            }
        }
        return false;
    }

    private static String extractBeanName(TypeNode type) {
        for (String annFqn : SpringAnnotations.STEREOTYPES) {
            AnnotationInfo ann = type.getAnnotation(annFqn);
            if (ann != null) {
                Optional<String> val = ann.getString("value");
                if (val.isPresent() && !val.get().isBlank()) {
                    return val.get();
                }
            }
        }
        String simple = type.simpleName();
        return simple.isEmpty() ? simple : Character.toLowerCase(simple.charAt(0)) + simple.substring(1);
    }

    private static String extractQualifier(List<AnnotationInfo> annotations) {
        for (AnnotationInfo ann : annotations) {
            if (SpringAnnotations.QUALIFIER.equals(ann.typeFqn())) {
                return ann.getString("value").orElse(null);
            }
        }
        return null;
    }

    private static List<String> extractProfiles(List<AnnotationInfo> annotations) {
        for (AnnotationInfo ann : annotations) {
            if (SpringAnnotations.PROFILE.equals(ann.typeFqn())) {
                return ann.getStringList("value");
            }
        }
        return List.of();
    }

    private static boolean matchesActiveProfiles(List<String> beanProfiles, List<String> activeProfiles) {
        if (beanProfiles.isEmpty()) {
            return true;
        }
        Set<String> active = new HashSet<>(activeProfiles == null ? List.of("default") : activeProfiles);
        for (String p : beanProfiles) {
            if (p.startsWith("!")) {
                if (!active.contains(p.substring(1))) {
                    return true;
                }
            } else if (active.contains(p)) {
                return true;
            }
        }
        return false;
    }

    private static String unwrapCollectionType(String typeFqn, String genericSignature) {
        if (genericSignature != null && (typeFqn.equals("java.util.List")
                || typeFqn.equals("java.util.Set")
                || typeFqn.equals("java.util.Collection"))) {
            // Simple extraction of first generic type argument like Ljava/util/List<Lcom/foo/Bar;>;
            int lt = genericSignature.indexOf('<');
            int gt = genericSignature.lastIndexOf('>');
            if (lt > 0 && gt > lt) {
                String inner = genericSignature.substring(lt + 1, gt);
                if (inner.startsWith("L") && inner.endsWith(";")) {
                    return inner.substring(1, inner.length() - 1).replace('/', '.');
                }
            }
        }
        return stripArray(typeFqn);
    }

    private static String stripArray(String type) {
        String t = type;
        while (t.endsWith("[]")) {
            t = t.substring(0, t.length() - 2);
        }
        return t;
    }

    private record BeanDefinition(
            String beanTypeFqn,
            NodeId definitionNodeId,
            String beanName,
            boolean primary,
            List<String> profiles,
            NodeId configClassId
    ) {}
}
