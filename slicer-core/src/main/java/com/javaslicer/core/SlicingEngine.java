package com.javaslicer.core;

import com.javaslicer.config.SlicerConfig;
import com.javaslicer.model.*;
import com.javaslicer.spi.FrameworkPlugin;
import com.javaslicer.spi.ProjectModel;
import com.javaslicer.spi.Worklist;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

/**
 * Fixpoint reachability engine computing the minimal {@link KeepSet} from cutpoints and active plugins.
 */
public final class SlicingEngine {
    private static final Logger log = LoggerFactory.getLogger(SlicingEngine.class);

    private final CutpointResolver cutpointResolver = new CutpointResolver();

    public KeepSet computeSlice(
            ProjectModel project,
            ProgramGraph graph,
            SlicerConfig config,
            List<FrameworkPlugin> activePlugins
    ) {
        KeepSet keepSet = new KeepSet();
        Deque<NodeId> queue = new ArrayDeque<>();

        Worklist worklist = new Worklist() {
            @Override
            public boolean markReachable(NodeId target, NodeId source, EdgeType edgeType, String detail) {
                if (target == null) {
                    return false;
                }
                if (keepSet.add(target, new GraphEdge(source, target, edgeType, detail == null ? "" : detail))) {
                    queue.add(target);
                    return true;
                }
                return false;
            }

            @Override
            public boolean isReachable(NodeId id) {
                return keepSet.contains(id);
            }

            @Override
            public void addWarning(String warning) {
                keepSet.addWarning(warning);
            }
        };

        // Track constructors that are invoked directly by project code (their parameters must not be pruned)
        Set<NodeId> directlyInvokedConstructors = findDirectlyInvokedConstructors(graph);
        // Track deferred constructor parameters for pruneConstructorParams mode
        Set<NodeId> deferredConstructors = new LinkedHashSet<>();

        // 1. Resolve and seed user cutpoints
        List<CutpointResolver.ResolvedCutpoint> seeds = cutpointResolver.resolveAll(config.resolvedCutpoints(), graph);
        for (CutpointResolver.ResolvedCutpoint seed : seeds) {
            worklist.markReachable(seed.nodeId(), null, EdgeType.SEED, seed.expression());
        }

        // 2. Let enabled plugins contribute bootstrap seeds (e.g. @SpringBootApplication)
        for (FrameworkPlugin plugin : activePlugins) {
            plugin.provideSeedNodes(graph, config, worklist);
        }

        // 3. Fixpoint loop (with constructor-param convergence)
        boolean converged = false;
        while (!converged) {
            while (!queue.isEmpty()) {
                NodeId currentId = queue.poll();
                Optional<GraphNode> nodeOpt = graph.getNode(currentId);

                if (nodeOpt.isEmpty()) {
                    // External type/artifact node not stored as full project node
                    handleUnindexedNode(currentId, graph, worklist);
                    continue;
                }

                GraphNode node = nodeOpt.get();
                if (node instanceof TypeNode typeNode) {
                    expandType(typeNode, graph, config, worklist, directlyInvokedConstructors, deferredConstructors);
                } else if (node instanceof MethodNode methodNode) {
                    expandMethod(methodNode, graph, config, worklist, directlyInvokedConstructors, deferredConstructors);
                } else if (node instanceof FieldNode fieldNode) {
                    expandField(fieldNode, graph, worklist);
                } else if (node instanceof ModuleNode moduleNode) {
                    if (moduleNode.parentModuleId() != null) {
                        worklist.markReachable(NodeId.module(moduleNode.parentModuleId()), moduleNode.id(), EdgeType.STRUCTURAL_ANCHOR, "parent module");
                    }
                }

                for (FrameworkPlugin plugin : activePlugins) {
                    plugin.onNodeReachable(node, graph, config, worklist);
                }
            }

            // Reconcile deferred constructor parameters:
            // Any param whose assigned field WAS reached must now mark its param type reachable (and trigger plugins for DI)
            boolean enqueuedAny = false;
            if (config.getSlicing().resolvedGranularity() == SlicerConfig.Granularity.METHOD
                    && config.getSlicing().isPruneConstructorParams()) {
                for (NodeId ctorId : deferredConstructors) {
                    Optional<GraphNode> nodeOpt = graph.getNode(ctorId);
                    if (nodeOpt.isEmpty() || !(nodeOpt.get() instanceof MethodNode ctor)) {
                        continue;
                    }
                    for (Map.Entry<Integer, String> entry : ctor.exclusiveParamFieldAssignments().entrySet()) {
                        int paramIdx = entry.getKey();
                        String fieldName = entry.getValue();
                        NodeId fieldId = NodeId.field(ctor.ownerFqn(), fieldName);
                        if (keepSet.contains(fieldId) && paramIdx < ctor.parameterTypes().size()) {
                            String paramType = stripArraySuffix(ctor.parameterTypes().get(paramIdx));
                            if (!isPrimitive(paramType)) {
                                if (worklist.markReachable(NodeId.type(paramType), ctorId, EdgeType.REFERENCES_TYPE, "kept constructor param #" + paramIdx)) {
                                    enqueuedAny = true;
                                }
                            }
                        }
                    }
                }
            }
            converged = !enqueuedAny && queue.isEmpty();
        }

        // Record pruned constructor parameters for SourcePruner
        if (config.getSlicing().resolvedGranularity() == SlicerConfig.Granularity.METHOD
                && config.getSlicing().isPruneConstructorParams()) {
            for (NodeId ctorId : deferredConstructors) {
                graph.getNode(ctorId)
                        .filter(MethodNode.class::isInstance)
                        .map(MethodNode.class::cast)
                        .ifPresent(ctor -> {
                            for (Map.Entry<Integer, String> entry : ctor.exclusiveParamFieldAssignments().entrySet()) {
                                NodeId fieldId = NodeId.field(ctor.ownerFqn(), entry.getValue());
                                if (!keepSet.contains(fieldId)) {
                                    keepSet.addPrunedConstructorParam(ctorId, entry.getKey());
                                }
                            }
                        });
            }
        }

        // 4. Let plugins claim runtime dependencies (e.g., spring-boot-starter-web, JDBC drivers)
        for (FrameworkPlugin plugin : activePlugins) {
            for (String dep : plugin.claimRuntimeDependencies(keepSet, project, graph, config)) {
                keepSet.claimRuntimeDependency(dep);
            }
        }

        log.info("Slicing fixpoint converged: {} kept nodes ({} project types, {} warnings)",
                keepSet.allNodes().size(), keepSet.keptProjectTypeFqns(graph).size(), keepSet.getWarnings().size());
        return keepSet;
    }

    private void handleUnindexedNode(NodeId id, ProgramGraph graph, Worklist worklist) {
        if (id.kind() == NodeKind.TYPE) {
            graph.findArtifactForType(id.key()).ifPresent(artifact ->
                    worklist.markReachable(artifact.id(), id, EdgeType.PROVIDED_BY_ARTIFACT, artifact.coordinates()));
        }
    }

    private void expandType(
            TypeNode type,
            ProgramGraph graph,
            SlicerConfig config,
            Worklist worklist,
            Set<NodeId> directlyInvokedConstructors,
            Set<NodeId> deferredConstructors
    ) {
        NodeId typeId = type.id();

        if (!type.isProjectType()) {
            graph.findArtifactForType(type.fqn()).ifPresent(artifact ->
                    worklist.markReachable(artifact.id(), typeId, EdgeType.PROVIDED_BY_ARTIFACT, artifact.coordinates()));
            return;
        }

        // Module anchor
        if (type.moduleId() != null) {
            worklist.markReachable(NodeId.module(type.moduleId()), typeId, EdgeType.DECLARED_IN_MODULE, "");
        }

        // Structural anchors: superclass, interfaces, enclosing class, class annotations, generic signature refs
        for (GraphEdge edge : graph.getOutgoing(typeId)) {
            if (edge.type() == EdgeType.EXTENDS
                    || edge.type() == EdgeType.IMPLEMENTS
                    || edge.type() == EdgeType.ENCLOSED_BY
                    || edge.type() == EdgeType.ANNOTATED_WITH
                    || edge.type() == EdgeType.REFERENCES_TYPE) {
                worklist.markReachable(edge.target(), typeId, edge.type(), edge.detail());
            }
        }

        List<MethodNode> methods = graph.getMethodsOf(type.fqn());

        // Always keep annotation attribute methods on @interface types
        if (type.isAnnotation()) {
            for (MethodNode m : methods) {
                worklist.markReachable(m.id(), typeId, EdgeType.STRUCTURAL_ANCHOR, "annotation attribute");
            }
        }

        // Always keep static initializer and constructors (subject to param pruning)
        for (MethodNode m : methods) {
            if (m.isStaticInitializer()) {
                worklist.markReachable(m.id(), typeId, EdgeType.STRUCTURAL_ANCHOR, "static initializer");
            } else if (m.isConstructor()) {
                worklist.markReachable(m.id(), typeId, EdgeType.STRUCTURAL_ANCHOR, "constructor");
            } else if (type.isEnum() && ("values".equals(m.name()) || "valueOf".equals(m.name()))) {
                worklist.markReachable(m.id(), typeId, EdgeType.STRUCTURAL_ANCHOR, "enum method");
            }
        }

        // Keep enum constant fields
        if (type.isEnum()) {
            for (FieldNode f : graph.getFieldsOf(type.fqn())) {
                if (f.isStatic() && f.isFinal()) {
                    worklist.markReachable(f.id(), typeId, EdgeType.STRUCTURAL_ANCHOR, "enum constant");
                }
            }
        }

        // Keep all fields if pruneUnusedFields is false or granularity is CLASS
        boolean keepAllMembers = config.getSlicing().resolvedGranularity() == SlicerConfig.Granularity.CLASS;
        if (keepAllMembers) {
            for (MethodNode m : methods) {
                worklist.markReachable(m.id(), typeId, EdgeType.CONTAINS, "class granularity");
            }
            for (FieldNode f : graph.getFieldsOf(type.fqn())) {
                worklist.markReachable(f.id(), typeId, EdgeType.CONTAINS, "class granularity");
            }
        } else if (!config.getSlicing().isPruneUnusedFields()) {
            for (FieldNode f : graph.getFieldsOf(type.fqn())) {
                worklist.markReachable(f.id(), typeId, EdgeType.STRUCTURAL_ANCHOR, "pruneUnusedFields=false");
            }
        }

        // Compiler safety: if this class implements an external interface (or extends an external non-Object class),
        // retain methods implementing external contracts (e.g. Formatter, Validator, WebMvcConfigurer, Comparable)
        retainExternalInterfaceOverrides(type, methods, graph, worklist);
    }

    private void retainExternalInterfaceOverrides(
            TypeNode type,
            List<MethodNode> methods,
            ProgramGraph graph,
            Worklist worklist
    ) {
        if (type.isInterface()) {
            return;
        }
        boolean hasExternalContract = false;
        for (String supertype : graph.getAllSupertypes(type.fqn())) {
            if ("java.lang.Object".equals(supertype) || "java.io.Serializable".equals(supertype)) {
                continue;
            }
            Optional<TypeNode> superNode = graph.getType(supertype);
            if (superNode.isEmpty() || !superNode.get().isProjectType()) {
                hasExternalContract = true;
                break;
            }
        }
        if (!hasExternalContract) {
            return;
        }
        // Keep public non-static non-constructor methods on types implementing external contracts
        // (conservative & safe against breaking compilation on external interface implementations)
        for (MethodNode m : methods) {
            boolean isPublic = (m.accessFlags() & 0x0001) != 0;
            if (isPublic && !m.isStatic() && !m.isConstructor() && !m.isStaticInitializer() && !m.isSynthetic()) {
                worklist.markReachable(m.id(), type.id(), EdgeType.OVERRIDES, "external supertype contract");
            }
        }
    }

    private void expandMethod(
            MethodNode method,
            ProgramGraph graph,
            SlicerConfig config,
            Worklist worklist,
            Set<NodeId> directlyInvokedConstructors,
            Set<NodeId> deferredConstructors
    ) {
        NodeId methodId = method.id();
        // Ensure declaring class is reachable
        worklist.markReachable(NodeId.type(method.ownerFqn()), methodId, EdgeType.CONTAINS, "declaring type");

        // Determine if this constructor qualifies for deferred exclusive-param pruning
        boolean deferExclusiveParams = method.isConstructor()
                && config.getSlicing().resolvedGranularity() == SlicerConfig.Granularity.METHOD
                && config.getSlicing().isPruneConstructorParams()
                && !method.exclusiveParamFieldAssignments().isEmpty()
                && !directlyInvokedConstructors.contains(methodId);

        Set<String> deferredFieldNames = Set.of();
        Set<String> deferredParamTypes = Set.of();
        if (deferExclusiveParams) {
            deferredConstructors.add(methodId);
            deferredFieldNames = new HashSet<>(method.exclusiveParamFieldAssignments().values());
            Set<String> types = new HashSet<>();
            for (Integer idx : method.exclusiveParamFieldAssignments().keySet()) {
                if (idx < method.parameterTypes().size()) {
                    types.add(stripArraySuffix(method.parameterTypes().get(idx)));
                }
            }
            deferredParamTypes = types;
        }

        // Follow outgoing edges from method
        boolean isOwnInitializer = (method.isConstructor() || method.isStaticInitializer())
                && config.getSlicing().resolvedGranularity() == SlicerConfig.Granularity.METHOD
                && config.getSlicing().isPruneUnusedFields();

        for (GraphEdge edge : graph.getOutgoing(methodId)) {
            // In constructors / static initializers, writing to an own field does not make that field "used"
            // if no reachable method ever reads it (e.g. inline field initializers like `private final int x = 42;`).
            if (isOwnInitializer && edge.type() == EdgeType.WRITES_FIELD && edge.target().kind() == NodeKind.FIELD) {
                String prefix = method.ownerFqn() + "#";
                if (edge.target().key().startsWith(prefix)) {
                    continue;
                }
            }

            if (deferExclusiveParams) {
                // Skip REFERENCES_TYPE for exclusively-assigned parameter types until field is needed
                if (edge.type() == EdgeType.REFERENCES_TYPE && edge.target().kind() == NodeKind.TYPE
                        && deferredParamTypes.contains(edge.target().key())) {
                    continue;
                }
            }

            if (edge.type() == EdgeType.CALLS) {
                worklist.markReachable(edge.target(), methodId, EdgeType.CALLS, edge.detail());
                handlePolymorphicCall(methodId, edge.target(), graph, config, worklist);
            } else {
                worklist.markReachable(edge.target(), methodId, edge.type(), edge.detail());
            }
        }

        // If this method overrides a method on a project supertype/interface, keep the supertype method signature too
        for (String supertype : graph.getAllSupertypes(method.ownerFqn())) {
            graph.getMethod(supertype, method.name(), method.descriptor()).ifPresent(superMethod ->
                    worklist.markReachable(superMethod.id(), methodId, EdgeType.OVERRIDES, "overrides supertype method"));
        }
    }

    private void handlePolymorphicCall(
            NodeId callerId,
            NodeId targetMethodId,
            ProgramGraph graph,
            SlicerConfig config,
            Worklist worklist
    ) {
        String key = targetMethodId.key();
        int hash = key.indexOf('#');
        int paren = key.indexOf('(', hash);
        if (hash < 0 || paren < 0) {
            return;
        }
        String targetOwner = key.substring(0, hash);
        String methodName = key.substring(hash + 1, paren);
        String descriptor = key.substring(paren);

        if ("<init>".equals(methodName) || "<clinit>".equals(methodName)) {
            return;
        }

        // Resolve inherited method on superclass if targetOwner doesn't declare it directly
        if (graph.getMethod(targetOwner, methodName, descriptor).isEmpty()) {
            for (String supertype : graph.getAllSupertypes(targetOwner)) {
                Optional<MethodNode> inherited = graph.getMethod(supertype, methodName, descriptor);
                if (inherited.isPresent()) {
                    worklist.markReachable(inherited.get().id(), callerId, EdgeType.CALLS, "inherited call");
                    break;
                }
            }
        }

        // Find overriding methods on project subtypes
        Set<TypeNode> subtypes = graph.getAllSubtypes(targetOwner);
        List<MethodNode> overrides = new ArrayList<>();
        for (TypeNode sub : subtypes) {
            if (!sub.isProjectType()) {
                continue;
            }
            graph.getMethod(sub.fqn(), methodName, descriptor).ifPresent(overrides::add);
        }

        if (overrides.isEmpty()) {
            return;
        }

        // If targetOwner is a Spring bean interface, SpringCorePlugin resolves DI implementations;
        // still follow direct polymorphic subtypes based on ambiguity policy when concrete subtypes exist.
        if (overrides.size() > 1) {
            SlicerConfig.AmbiguityPolicy policy = config.getSlicing().resolvedAmbiguityPolicy();
            if (policy == SlicerConfig.AmbiguityPolicy.FAIL) {
                throw new IllegalStateException("Ambiguous polymorphic call to " + targetMethodId
                        + " with " + overrides.size() + " implementations: "
                        + overrides.stream().map(MethodNode::ownerFqn).toList());
            }
            worklist.addWarning("Polymorphic call " + targetOwner + "#" + methodName + " has "
                    + overrides.size() + " project implementations: "
                    + overrides.stream().map(MethodNode::ownerFqn).toList());
        }

        for (MethodNode override : overrides) {
            worklist.markReachable(override.id(), callerId, EdgeType.OVERRIDES, "polymorphic implementation");
        }
    }

    private void expandField(FieldNode field, ProgramGraph graph, Worklist worklist) {
        NodeId fieldId = field.id();
        worklist.markReachable(NodeId.type(field.ownerFqn()), fieldId, EdgeType.CONTAINS, "declaring type");
        for (GraphEdge edge : graph.getOutgoing(fieldId)) {
            worklist.markReachable(edge.target(), fieldId, edge.type(), edge.detail());
        }
    }

    private Set<NodeId> findDirectlyInvokedConstructors(ProgramGraph graph) {
        Set<NodeId> invoked = new HashSet<>();
        for (MethodNode m : graph.allMethods()) {
            for (GraphEdge edge : graph.getOutgoing(m.id())) {
                if (edge.type() == EdgeType.CALLS && edge.target().key().contains("#<init>(")) {
                    invoked.add(edge.target());
                }
            }
        }
        return invoked;
    }

    private static String stripArraySuffix(String type) {
        String t = type;
        while (t.endsWith("[]")) {
            t = t.substring(0, t.length() - 2);
        }
        return t;
    }

    private static boolean isPrimitive(String type) {
        return switch (type) {
            case "boolean", "byte", "char", "short", "int", "long", "float", "double", "void" -> true;
            default -> false;
        };
    }
}
