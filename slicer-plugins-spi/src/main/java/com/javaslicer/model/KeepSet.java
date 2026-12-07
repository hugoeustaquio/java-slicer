package com.javaslicer.model;

import java.util.*;

public final class KeepSet {
    private final Set<NodeId> keptNodes = new LinkedHashSet<>();
    private final Map<NodeId, GraphEdge> provenance = new LinkedHashMap<>();
    private final Map<NodeId, Set<Integer>> prunedConstructorParams = new HashMap<>();
    private final Set<String> claimedRuntimeDependencies = new LinkedHashSet<>();
    private final List<String> warnings = new ArrayList<>();

    public boolean add(NodeId target, GraphEdge cause) {
        boolean isNew = keptNodes.add(target);
        if (isNew && cause != null) {
            provenance.put(target, cause);
        }
        return isNew;
    }

    public boolean contains(NodeId id) {
        return keptNodes.contains(id);
    }

    public Set<NodeId> allNodes() {
        return Collections.unmodifiableSet(keptNodes);
    }

    public Optional<GraphEdge> getProvenance(NodeId id) {
        return Optional.ofNullable(provenance.get(id));
    }

    public List<GraphEdge> traceToSeed(NodeId target) {
        List<GraphEdge> path = new ArrayList<>();
        Set<NodeId> seen = new HashSet<>();
        NodeId current = target;
        while (current != null && seen.add(current)) {
            GraphEdge edge = provenance.get(current);
            if (edge == null) {
                break;
            }
            path.add(edge);
            if (edge.type() == EdgeType.SEED || edge.type() == EdgeType.FRAMEWORK_ENTRYPOINT || edge.source() == null) {
                break;
            }
            current = edge.source();
        }
        Collections.reverse(path);
        return path;
    }

    public void addPrunedConstructorParam(NodeId constructorId, int paramIndex) {
        prunedConstructorParams.computeIfAbsent(constructorId, k -> new TreeSet<>()).add(paramIndex);
    }

    public Set<Integer> getPrunedConstructorParams(NodeId constructorId) {
        return prunedConstructorParams.getOrDefault(constructorId, Set.of());
    }

    public Map<NodeId, Set<Integer>> allPrunedConstructorParams() {
        return Collections.unmodifiableMap(prunedConstructorParams);
    }

    public void claimRuntimeDependency(String groupAndArtifact) {
        claimedRuntimeDependencies.add(groupAndArtifact);
    }

    public Set<String> getClaimedRuntimeDependencies() {
        return Collections.unmodifiableSet(claimedRuntimeDependencies);
    }

    public void addWarning(String warning) {
        if (!warnings.contains(warning)) {
            warnings.add(warning);
        }
    }

    public List<String> getWarnings() {
        return Collections.unmodifiableList(warnings);
    }

    public Set<String> keptProjectTypeFqns(ProgramGraph graph) {
        Set<String> fqns = new LinkedHashSet<>();
        for (NodeId id : keptNodes) {
            if (id.kind() == NodeKind.TYPE) {
                graph.getType(id.key())
                        .filter(TypeNode::isProjectType)
                        .ifPresent(t -> fqns.add(t.fqn()));
            }
        }
        return fqns;
    }

    public Set<String> keptModuleIds(ProgramGraph graph) {
        Set<String> modules = new LinkedHashSet<>();
        for (NodeId id : keptNodes) {
            if (id.kind() == NodeKind.MODULE) {
                modules.add(id.key());
            } else if (id.kind() == NodeKind.TYPE) {
                graph.getType(id.key())
                        .filter(TypeNode::isProjectType)
                        .map(TypeNode::moduleId)
                        .filter(Objects::nonNull)
                        .ifPresent(modules::add);
            }
        }
        return modules;
    }
}
