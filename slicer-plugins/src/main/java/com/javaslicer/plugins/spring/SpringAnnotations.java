package com.javaslicer.plugins.spring;

import java.util.Set;

final class SpringAnnotations {
    private SpringAnnotations() {}

    static final String SPRING_BOOT_APP = "org.springframework.boot.autoconfigure.SpringBootApplication";
    static final String CONFIGURATION = "org.springframework.context.annotation.Configuration";
    static final String COMPONENT = "org.springframework.stereotype.Component";
    static final String SERVICE = "org.springframework.stereotype.Service";
    static final String REPOSITORY = "org.springframework.stereotype.Repository";
    static final String CONTROLLER = "org.springframework.stereotype.Controller";
    static final String REST_CONTROLLER = "org.springframework.web.bind.annotation.RestController";
    static final String CONTROLLER_ADVICE = "org.springframework.web.bind.annotation.ControllerAdvice";
    static final String REST_CONTROLLER_ADVICE = "org.springframework.web.bind.annotation.RestControllerAdvice";

    static final Set<String> STEREOTYPES = Set.of(
            COMPONENT, SERVICE, REPOSITORY, CONTROLLER, REST_CONTROLLER,
            CONFIGURATION, CONTROLLER_ADVICE, REST_CONTROLLER_ADVICE
    );

    static final String BEAN = "org.springframework.context.annotation.Bean";
    static final String PRIMARY = "org.springframework.context.annotation.Primary";
    static final String PROFILE = "org.springframework.context.annotation.Profile";
    static final String QUALIFIER = "org.springframework.beans.factory.annotation.Qualifier";

    static final Set<String> INJECTION_ANNOTATIONS = Set.of(
            "org.springframework.beans.factory.annotation.Autowired",
            "jakarta.inject.Inject",
            "javax.inject.Inject",
            "jakarta.annotation.Resource",
            "javax.annotation.Resource"
    );

    static final Set<String> LIFECYCLE_ANNOTATIONS = Set.of(
            "jakarta.annotation.PostConstruct",
            "javax.annotation.PostConstruct",
            "jakarta.annotation.PreDestroy",
            "javax.annotation.PreDestroy"
    );

    static final Set<String> REQUEST_MAPPINGS = Set.of(
            "org.springframework.web.bind.annotation.RequestMapping",
            "org.springframework.web.bind.annotation.GetMapping",
            "org.springframework.web.bind.annotation.PostMapping",
            "org.springframework.web.bind.annotation.PutMapping",
            "org.springframework.web.bind.annotation.DeleteMapping",
            "org.springframework.web.bind.annotation.PatchMapping"
    );

    static final String INIT_BINDER = "org.springframework.web.bind.annotation.InitBinder";
    static final String MODEL_ATTRIBUTE = "org.springframework.web.bind.annotation.ModelAttribute";
    static final String EXCEPTION_HANDLER = "org.springframework.web.bind.annotation.ExceptionHandler";

    static final Set<String> JPA_ENTITY_ANNOTATIONS = Set.of(
            "jakarta.persistence.Entity",
            "javax.persistence.Entity",
            "jakarta.persistence.MappedSuperclass",
            "javax.persistence.MappedSuperclass",
            "jakarta.persistence.Embeddable",
            "javax.persistence.Embeddable"
    );

    static final Set<String> JPA_RELATION_ANNOTATIONS = Set.of(
            "jakarta.persistence.OneToMany", "javax.persistence.OneToMany",
            "jakarta.persistence.ManyToOne", "javax.persistence.ManyToOne",
            "jakarta.persistence.OneToOne", "javax.persistence.OneToOne",
            "jakarta.persistence.ManyToMany", "javax.persistence.ManyToMany",
            "jakarta.persistence.Embedded", "javax.persistence.Embedded"
    );

    static final Set<String> SPRING_DATA_REPOSITORIES = Set.of(
            "org.springframework.data.repository.Repository",
            "org.springframework.data.repository.CrudRepository",
            "org.springframework.data.repository.ListCrudRepository",
            "org.springframework.data.repository.PagingAndSortingRepository",
            "org.springframework.data.repository.ListPagingAndSortingRepository",
            "org.springframework.data.jpa.repository.JpaRepository"
    );

    static final Set<String> CACHE_ANNOTATIONS = Set.of(
            "org.springframework.cache.annotation.Cacheable",
            "org.springframework.cache.annotation.CacheEvict",
            "org.springframework.cache.annotation.CachePut",
            "org.springframework.cache.annotation.Caching"
    );

    static final String ENABLE_CACHING = "org.springframework.cache.annotation.EnableCaching";
}
