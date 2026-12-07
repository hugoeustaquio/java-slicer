package com.javaslicer.model;

public enum EdgeType {
    // Seeds
    SEED,
    FRAMEWORK_ENTRYPOINT,

    // Structural
    CONTAINS,
    EXTENDS,
    IMPLEMENTS,
    ENCLOSED_BY,
    DECLARED_IN_MODULE,
    PROVIDED_BY_ARTIFACT,
    STRUCTURAL_ANCHOR,

    // Behavioral (Core Java)
    CALLS,
    READS_FIELD,
    WRITES_FIELD,
    INSTANTIATES,
    REFERENCES_TYPE,
    ANNOTATED_WITH,
    OVERRIDES,

    // Framework-Implicit
    DI_INJECTS,
    MVC_LIFECYCLE_HOOK,
    JPA_MANAGES_ENTITY,
    JPA_ENTITY_RELATION,
    MYBATIS_MAPS_XML,
    RUNTIME_DEPENDENCY
}
