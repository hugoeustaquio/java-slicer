package com.javaslicer.plugins.spring;

import com.javaslicer.config.SlicerConfig;
import com.javaslicer.model.*;
import com.javaslicer.spi.FrameworkPlugin;
import com.javaslicer.spi.ProjectModel;
import com.javaslicer.spi.Worklist;

import java.util.*;

/**
 * Resolves Spring Data JPA repositories (synthesized proxies with no source impl) and
 * JPA/Hibernate entity hierarchies and relationship graphs ({@code @Entity}, {@code @MappedSuperclass},
 * {@code @OneToMany}, {@code @ManyToOne}, {@code @OneToOne}, {@code @ManyToMany}, {@code @Embedded}).
 */
public final class SpringJpaPlugin implements FrameworkPlugin {

    private static final int ACC_TRANSIENT = 0x0080;

    @Override
    public String id() {
        return "spring-jpa";
    }

    @Override
    public boolean isEnabled(SlicerConfig config) {
        return config.getFrameworks().getJpa().isEnabled();
    }

    @Override
    public void onNodeReachable(GraphNode node, ProgramGraph graph, SlicerConfig config, Worklist worklist) {
        if (!(node instanceof TypeNode type) || !type.isProjectType()) {
            return;
        }

        // 1. Spring Data Repository interface -> pull in managed @Entity and ID type
        if (type.isInterface() && isSpringDataRepository(type, graph)) {
            for (String typeArg : extractGenericClassTypes(type.genericSignature())) {
                if (graph.getType(typeArg).filter(TypeNode::isProjectType).isPresent()) {
                    worklist.markReachable(NodeId.type(typeArg), type.id(), EdgeType.JPA_MANAGES_ENTITY,
                            "Spring Data Repository managed type");
                }
            }
        }

        // 2. JPA Entity / MappedSuperclass / Embeddable -> keep persistent fields, getters/setters, and entity relations
        if (isJpaModelType(type)) {
            retainEntityMembersAndRelations(type, graph, config, worklist);
        }
    }

    private void retainEntityMembersAndRelations(
            TypeNode entity,
            ProgramGraph graph,
            SlicerConfig config,
            Worklist worklist
    ) {
        for (FieldNode field : graph.getFieldsOf(entity.fqn())) {
            if (field.isStatic() || field.isSynthetic() || (field.accessFlags() & ACC_TRANSIENT) != 0) {
                continue;
            }
            if (field.hasAnnotation("jakarta.persistence.Transient") || field.hasAnnotation("javax.persistence.Transient")) {
                continue;
            }
            // Keep persistent fields so Hibernate metamodel matches schema
            worklist.markReachable(field.id(), entity.id(), EdgeType.STRUCTURAL_ANCHOR, "JPA persistent field");

            if (config.getFrameworks().getJpa().isFollowEntityRelations() && hasRelationAnnotation(field)) {
                // Follow direct type and generic collection element type (e.g. Set<Pet>)
                if (graph.getType(field.typeFqn()).filter(TypeNode::isProjectType).isPresent()) {
                    worklist.markReachable(NodeId.type(field.typeFqn()), field.id(), EdgeType.JPA_ENTITY_RELATION,
                            "JPA relationship field " + field.name());
                }
                for (String target : extractGenericClassTypes(field.genericSignature())) {
                    if (graph.getType(target).filter(TypeNode::isProjectType).isPresent()) {
                        worklist.markReachable(NodeId.type(target), field.id(), EdgeType.JPA_ENTITY_RELATION,
                                "JPA relationship collection " + field.name());
                    }
                }
            }
        }

        // Keep standard JavaBean getters/setters & no-arg constructor (needed by Hibernate/Thymeleaf/Jackson)
        for (MethodNode m : graph.getMethodsOf(entity.fqn())) {
            if (m.isSynthetic() || m.isBridge()) {
                continue;
            }
            if (m.isConstructor()
                    || m.name().startsWith("get")
                    || m.name().startsWith("set")
                    || m.name().startsWith("is")
                    || "equals".equals(m.name())
                    || "hashCode".equals(m.name())
                    || "toString".equals(m.name())) {
                worklist.markReachable(m.id(), entity.id(), EdgeType.STRUCTURAL_ANCHOR, "JPA entity accessor/contract");
            }
        }
    }

    @Override
    public Set<String> claimRuntimeDependencies(KeepSet keepSet, ProjectModel project, ProgramGraph graph, SlicerConfig config) {
        boolean hasJpa = keepSet.keptProjectTypeFqns(graph).stream()
                .map(graph::getType)
                .flatMap(Optional::stream)
                .anyMatch(t -> isJpaModelType(t) || isSpringDataRepository(t, graph));
        if (!hasJpa) {
            return Set.of();
        }
        return Set.of(
                "org.springframework.boot:spring-boot-starter-data-jpa",
                "com.h2database:h2",
                "com.mysql:mysql-connector-j",
                "org.postgresql:postgresql"
        );
    }

    private static boolean isJpaModelType(TypeNode type) {
        for (String ann : SpringAnnotations.JPA_ENTITY_ANNOTATIONS) {
            if (type.hasAnnotation(ann)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasRelationAnnotation(FieldNode field) {
        for (String ann : SpringAnnotations.JPA_RELATION_ANNOTATIONS) {
            if (field.hasAnnotation(ann)) {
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

    private static List<String> extractGenericClassTypes(String signature) {
        if (signature == null || signature.isBlank()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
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
                if (nested >= 0) raw = raw.substring(0, nested);
                result.add(raw.replace('/', '.'));
                pos = semi + 1;
            }
            idx = end + 1;
        }
        return result;
    }
}
