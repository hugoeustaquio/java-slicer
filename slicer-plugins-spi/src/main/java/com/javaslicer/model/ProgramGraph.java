package com.javaslicer.model;

import java.util.*;
import java.util.stream.Collectors;

public final class ProgramGraph {
    private final Map<NodeId, GraphNode> nodes = new LinkedHashMap<>();
    private final Map<NodeId, List<GraphEdge>> outgoing = new HashMap<>();
    private final Map<NodeId, List<GraphEdge>> incoming = new HashMap<>();

    private final Map<String, List<MethodNode>> methodsByOwner = new HashMap<>();
    private final Map<String, List<FieldNode>> fieldsByOwner = new HashMap<>();
    private final Map<String, Set<String>> directSubtypes = new HashMap<>();
    private final Map<String, ArtifactNode> typeToArtifact = new HashMap<>();

    public void addNode(GraphNode node) {
        nodes.put(node.id(), node);
        if (node instanceof MethodNode m) {
            methodsByOwner.computeIfAbsent(m.ownerFqn(), k -> new ArrayList<>()).add(m);
        } else if (node instanceof FieldNode f) {
            fieldsByOwner.computeIfAbsent(f.ownerFqn(), k -> new ArrayList<>()).add(f);
        } else if (node instanceof TypeNode t) {
            if (t.superClassFqn() != null && !t.superClassFqn().equals("java.lang.Object")) {
                directSubtypes.computeIfAbsent(t.superClassFqn(), k -> new LinkedHashSet<>()).add(t.fqn());
            }
            for (String iface : t.interfaceFqns()) {
                directSubtypes.computeIfAbsent(iface, k -> new LinkedHashSet<>()).add(t.fqn());
            }
        }
    }

    public void addEdge(GraphEdge edge) {
        outgoing.computeIfAbsent(edge.source(), k -> new ArrayList<>()).add(edge);
        incoming.computeIfAbsent(edge.target(), k -> new ArrayList<>()).add(edge);
    }

    public void addEdge(NodeId source, NodeId target, EdgeType type, String detail) {
        addEdge(new GraphEdge(source, target, type, detail));
    }

    public void registerTypeArtifact(String typeFqn, ArtifactNode artifact) {
        typeToArtifact.putIfAbsent(typeFqn, artifact);
        nodes.putIfAbsent(artifact.id(), artifact);
    }

    public Optional<ArtifactNode> findArtifactForType(String typeFqn) {
        return Optional.ofNullable(typeToArtifact.get(typeFqn));
    }

    public Optional<GraphNode> getNode(NodeId id) {
        return Optional.ofNullable(nodes.get(id));
    }

    public Optional<TypeNode> getType(String fqn) {
        GraphNode n = nodes.get(NodeId.type(fqn));
        return n instanceof TypeNode t ? Optional.of(t) : Optional.empty();
    }

    public Optional<MethodNode> getMethod(String ownerFqn, String name, String descriptor) {
        GraphNode n = nodes.get(NodeId.method(ownerFqn, name, descriptor));
        return n instanceof MethodNode m ? Optional.of(m) : Optional.empty();
    }

    public Optional<FieldNode> getField(String ownerFqn, String name) {
        GraphNode n = nodes.get(NodeId.field(ownerFqn, name));
        return n instanceof FieldNode f ? Optional.of(f) : Optional.empty();
    }

    public List<MethodNode> getMethodsOf(String ownerFqn) {
        return methodsByOwner.getOrDefault(ownerFqn, List.of());
    }

    public List<FieldNode> getFieldsOf(String ownerFqn) {
        return fieldsByOwner.getOrDefault(ownerFqn, List.of());
    }

    public List<GraphEdge> getOutgoing(NodeId id) {
        return outgoing.getOrDefault(id, List.of());
    }

    public List<GraphEdge> getIncoming(NodeId id) {
        return incoming.getOrDefault(id, List.of());
    }

    public Collection<GraphNode> allNodes() {
        return Collections.unmodifiableCollection(nodes.values());
    }

    public List<TypeNode> allProjectTypes() {
        return nodes.values().stream()
                .filter(TypeNode.class::isInstance)
                .map(TypeNode.class::cast)
                .filter(TypeNode::isProjectType)
                .toList();
    }

    public List<MethodNode> allMethods() {
        return nodes.values().stream()
                .filter(MethodNode.class::isInstance)
                .map(MethodNode.class::cast)
                .toList();
    }

    public List<TypeNode> getTypesWithAnnotation(String annotationFqn) {
        return allProjectTypes().stream()
                .filter(t -> t.hasAnnotation(annotationFqn))
                .toList();
    }

    /**
     * Returns all transitive project subtypes (subclasses and implementing classes/interfaces) of {@code targetFqn}.
     */
    public Set<TypeNode> getAllSubtypes(String targetFqn) {
        Set<TypeNode> result = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        queue.add(targetFqn);
        visited.add(targetFqn);

        while (!queue.isEmpty()) {
            String current = queue.poll();
            for (String sub : directSubtypes.getOrDefault(current, Set.of())) {
                if (visited.add(sub)) {
                    getType(sub).ifPresent(result::add);
                    queue.add(sub);
                }
            }
        }
        return result;
    }

    /**
     * Checks whether {@code candidateFqn} is assignable to {@code targetFqn} using indexed hierarchy information.
     */
    public boolean isSubtypeOf(String candidateFqn, String targetFqn) {
        if (candidateFqn.equals(targetFqn)) {
            return true;
        }
        Deque<String> queue = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        queue.add(candidateFqn);
        visited.add(candidateFqn);

        while (!queue.isEmpty()) {
            String curr = queue.poll();
            Optional<TypeNode> typeOpt = getType(curr);
            if (typeOpt.isEmpty()) {
                continue;
            }
            TypeNode type = typeOpt.get();
            if (type.superClassFqn() != null) {
                if (type.superClassFqn().equals(targetFqn)) {
                    return true;
                }
                if (visited.add(type.superClassFqn())) {
                    queue.add(type.superClassFqn());
                }
            }
            for (String iface : type.interfaceFqns()) {
                if (iface.equals(targetFqn)) {
                    return true;
                }
                if (visited.add(iface)) {
                    queue.add(iface);
                }
            }
        }
        return false;
    }

    public List<String> getAllSupertypes(String typeFqn) {
        List<String> result = new ArrayList<>();
        Deque<String> queue = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        queue.add(typeFqn);
        visited.add(typeFqn);

        while (!queue.isEmpty()) {
            String curr = queue.poll();
            Optional<TypeNode> typeOpt = getType(curr);
            if (typeOpt.isEmpty()) {
                continue;
            }
            TypeNode type = typeOpt.get();
            if (type.superClassFqn() != null && visited.add(type.superClassFqn())) {
                result.add(type.superClassFqn());
                queue.add(type.superClassFqn());
            }
            for (String iface : type.interfaceFqns()) {
                if (visited.add(iface)) {
                    result.add(iface);
                    queue.add(iface);
                }
            }
        }
        return result;
    }

    public Map<String, ArtifactNode> getAllArtifactMappings() {
        return Collections.unmodifiableMap(typeToArtifact);
    }

    public List<ArtifactNode> allArtifacts() {
        return nodes.values().stream()
                .filter(ArtifactNode.class::isInstance)
                .map(ArtifactNode.class::cast)
                .collect(Collectors.toList());
    }
}
