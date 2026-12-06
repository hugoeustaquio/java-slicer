# Project Roadmap & MVP Acceptance Criteria

This roadmap breaks `java-slicer` into incremental milestones, using **[Spring PetClinic](https://github.com/spring-projects/spring-petclinic)** as the concrete end-to-end MVP benchmark for both Maven and Gradle.

---

## Phase 0: Foundations & Contracts
**Goal:** Establish the repository skeleton, YAML configuration parser, and core domain model before implementing heavy analysis.

- [ ] Set up multi-module build (`slicer-cli`, `slicer-core`, `slicer-build`, `slicer-index`, `slicer-prune`, `slicer-plugins-spi`, `slicer-plugins`).
- [ ] Implement YAML configuration loader & validator (`java-slicer.yml` schema) with Picocli CLI (`slice`, `validate`).
- [ ] Define the **Program Graph IR** (`ModuleNode`, `TypeNode`, `MethodNode`, `FieldNode`, `ResourceNode`, `ArtifactNode`, typed edges with provenance).
- [ ] Define core SPI interfaces: `BuildToolAdapter`, `SourcePruner`, `FrameworkPlugin`, `ResourceStrategy`.

---

## Phase 1: MVP — Slicing Spring PetClinic (Maven & Gradle)
**Goal:** Produce a compilable, runnable vertical slice of Spring PetClinic from one or more controller cutpoints, supporting both Maven and Gradle builds.

### Build & Indexing
- [ ] **Maven Adapter:** Resolve project metadata, source/resource roots, classpath JARs, and trigger compilation via Maven wrapper/local Maven.
- [ ] **Gradle Adapter:** Resolve the same metadata via the Gradle Tooling API.
- [ ] **ASM Bytecode Indexer:** Index compiled `.class` files into the Program Graph (types, methods, fields, invocations, lambdas via `invokedynamic`, inheritance, annotations) and map bytecode classes back to `.java` source files.

### Core Slicing & Pruning
- [ ] Cutpoint parser (`Class#method(ParamTypes)`, overloaded method matching, multi-cutpoint support).
- [ ] Fixpoint reachability engine (member-level reachability + structural anchors + `class` fallback mode).
- [ ] **OpenRewrite `SourcePruner`:** Prune unkept methods, unused fields, and unused imports inside retained `.java` files while preserving formatting and comments.
- [ ] **`COPY_ALL` Resource Strategy:** Copy `src/main/resources` verbatim for retained modules.
- [ ] **Build Emitter & Verifier:** Copy build wrappers (`mvnw`/`gradlew`) and build files (`pom.xml` / `build.gradle`), then verify output compilation automatically.

### v1 Framework Plugins
- [ ] **`spring-core`:** `@SpringBootApplication` entrypoint retention, `@Autowired`/constructor DI resolution, `@Configuration`/`@Bean` pruning.
- [ ] **`spring-mvc`:** `@InitBinder`, `@ModelAttribute`, `@ExceptionHandler`, `Formatter`/`Converter`, `WebMvcConfigurer`, `@ControllerAdvice`.
- [ ] **`spring-jpa`:** `JpaRepository`/`CrudRepository` proxy recognition, `@Entity` inheritance & relationship closure (`@OneToMany`, `@ManyToOne`, `@MappedSuperclass`).
- [ ] **`spring-common-extras`:** `@Cacheable` + `CacheConfiguration`, `@Valid` + custom `Validator`.

### MVP Acceptance Criteria (Spring PetClinic)
Given a `java-slicer.yml` targeting only owner-lookup cutpoints in Spring PetClinic:
```yaml
cutpoints:
  - org.springframework.samples.petclinic.owner.OwnerController#processFindForm(int, Owner, BindingResult, Model)
  - org.springframework.samples.petclinic.owner.OwnerController#showOwner(int)
```
The MVP succeeds when:
1. **Vet domain is excluded:** `VetController`, `VetRepository`, `Vet`, `Vets`, `Specialty`, and unrelated controller methods (e.g., `VisitController`, `PetController` creation/update methods) are dropped from the sliced source.
2. **Owner/Pet backend stays intact:** `PetClinicApplication`, pruned `OwnerController` (with `@InitBinder`/`@ModelAttribute`), `OwnerRepository`, and the required JPA entity hierarchy (`Owner`, `Person`, `NamedEntity`, `BaseEntity`, `Pet`, `PetType`, `Visit`) are retained.
3. **Compiles cleanly on both build tools:** `./mvnw test-compile` (Maven mode) and `./gradlew compileJava` (Gradle mode) exit with code `0` in the output directory.
4. **Boots & serves the sliced endpoint:** Starting the sliced app (`./mvnw spring-boot:run` or `./gradlew bootRun`) boots cleanly without Spring DI or Hibernate validation errors, and `GET /owners?lastName=` / `GET /owners/1` responds with HTTP `200`.

---

## Phase 2: Precision, Multi-Module & Build Dependency Pruning
**Goal:** Make `java-slicer` production-ready for real multi-module enterprise monoliths.

- [ ] **Constructor Parameter Pruning:** Safely remove unused constructor-injected parameters & assignments, re-converging the fixpoint graph to drop unused Spring beans.
- [ ] **External Dependency Pruning:** Map referenced external types via JAR symbol index back to declared Maven/Gradle dependencies; prune unused declarations from `pom.xml` / `build.gradle` while protecting runtime-scope deps and plugin-claimed starters.
- [ ] **Multi-Module Preservation:** Prune `<modules>` in Maven parent POMs and `include(...)` in Gradle `settings.gradle`, plus drop inter-module dependencies on excluded modules.
- [ ] **Ambiguity & Profile Filtering:** Filter Spring beans using active `@Profile` and `application.properties`/`application.yml` `@ConditionalOnProperty` evaluation.
- [ ] **Lombok & MapStruct Awareness:** Map bytecode-generated accessors/constructors/mappers back to source declarations so AST pruning never strips annotation-driven members.
- [ ] **Slice Provenance Report & `explain` CLI:** Emit `slice-report.md` with size reduction metrics, shortest-path provenance traces, and ambiguity/reflection warnings.

---

## Phase 3: Enterprise Framework Ecosystem & Microservice Extraction
**Goal:** Expand framework coverage and add deeper resource/config slicing for true microservice extraction.

- [ ] **MyBatis Plugin:** Link `@Mapper` interfaces to XML `<mapper>` statements, `<resultMap>`, and `<include refid>` fragments, with optional XML statement pruning.
- [ ] **Jackson Plugin:** Follow `@JsonSubTypes`, custom serializers/deserializers, and preserve DTO serialization contracts.
- [ ] **Spring AOP & Events Plugin:** Resolve `@Aspect` pointcuts and `ApplicationEventPublisher` → `@EventListener` edges.
- [ ] **Selective Resource & Config Slicing:** Prune unused `application.yml` / `application.properties` keys (via `@Value` and `@ConfigurationProperties` binding) and selectively filter templates/SQL files.
- [ ] **Test Slicing (`includeTests: true`):** Optionally extract and prune unit/integration tests that exercise the sliced cutpoints.
- [ ] **Additional DI Frameworks:** Plugins for Jakarta CDI, Guice, Quarkus, and Micronaut.
