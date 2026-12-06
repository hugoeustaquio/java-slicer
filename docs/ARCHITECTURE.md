# Architecture

`java-slicer` extracts a minimal, compilable, and runnable Java project (slice) from an existing Maven or Gradle codebase, starting from one or more user-defined cutpoints (package, class, and method signatures).

## Goals & Primary Use Cases

1. **Microservice Extraction (Primary):** Carve a vertical slice (e.g., one or more REST endpoints or service entrypoints) out of a larger application while keeping the original build tool, runtime framework, and module structure so it runs on the same JVM with the same commands (`mvn spring-boot:run`, `gradle bootRun`, etc.).
2. **Faster Analysis & Tooling:** Produce a smaller, isolated codebase for faster static analysis, migration experiments, refactoring, or debugging.
3. **Reduced AI Context:** Shrink large enterprise repositories down to only the code and dependencies relevant to a specific feature or execution path.

---

## High-Level Pipeline

Rather than mutating ASTs directly during discovery, `java-slicer` separates **dependency graph discovery** from **source code rewriting**. The system is organized as a five-stage pipeline:

```mermaid
flowchart LR
    Config["YAML Config\n(cutpoints & options)"] --> Loader["1. Build Loader\n(Maven / Gradle)"]
    Loader --> Indexer["2. Semantic Indexer\n(ASM Bytecode + Resources)"]
    Indexer --> Expander["3. Fixpoint Graph Expander\n(Core Java + Framework Plugins)"]
    Expander --> Pruner["4. Pruner & Emitter\n(OpenRewrite LST + Resources)"]
    Pruner --> Verifier["5. Verifier & Reporter\n(Build Compile + Slice Report)"]
```

### Stage 1: Build & Project Loader
- Auto-detects or reads the configured build system (**Maven** or **Gradle**).
- Resolves the module graph (single-module or multi-module), source roots, resource roots, configured Java version, and the full resolved classpath (external JARs mapped to Maven/Gradle coordinates).
- Ensures compiled bytecode (`.class` files) is available by triggering compilation via the target project's own build tool when needed.

### Stage 2: Semantic Indexer (Program Graph Construction)
- Scans compiled `.class` files across all project modules using **ASM** to build a fast, compiler-accurate **Program Graph** (Intermediate Representation).
- Indexes the external classpath JARs into a lightweight symbol-to-artifact index (`class FQN -> groupId:artifactId:version`).
- Indexes non-Java project artifacts (configs, XML descriptors, service files) via registered framework indexers.
- Maps bytecode symbols back to their corresponding `.java` source files.

### Stage 3: Fixpoint Graph Expander
- Resolves the user's configured **cutpoints** into seed nodes in the Program Graph.
- Iteratively expands reachable nodes until a **fixpoint** is reached (no new nodes or edges discovered).
- Runs two layers of resolvers during expansion:
  1. **Core Java Resolver:** Follows method invocations, field accesses, type references, inheritance/interface hierarchies, annotations, constructors, static initializers, and enclosing classes.
  2. **Framework Plugin Resolvers (SPI):** Injects *implicit runtime edges* that static Java syntax does not express (e.g., Spring DI wiring, Spring MVC `@InitBinder`/`@ModelAttribute`, Spring Data JPA repositories & entities, MyBatis XML mappers).

### Stage 4: Pruner & Project Emitter
- Computes the exact set of kept modules, source files, members (methods/fields/constructors), resources, and external dependencies.
- Uses **OpenRewrite** (behind an internal `SourcePruner` abstraction) to:
  - Prune unkept methods, unused fields, unused injected constructor parameters, and dead imports from retained `.java` files while preserving original formatting and comments.
  - Prune `pom.xml` / `build.gradle` / `settings.gradle` to retain only kept modules and required dependencies.
- Copies or slices resources according to the configured resource strategy (`copy_all` in MVP).
- Preserves the original project's build wrapper scripts (`mvnw`, `gradlew`), module directory layout, and framework bootstrap files.

### Stage 5: Verifier & Reporter
- Optionally invokes the target project's build tool (`mvn test-compile` / `gradle compileJava`) on the generated output directory to verify that the slice compiles cleanly.
- Generates a `slice-report.md` summarizing size reduction metrics, dependency provenance (*why* each class/dependency was retained), and any warnings or unresolved ambiguities.

---

## Hybrid Technology Stack

| Component | Technology | Responsibility |
| :--- | :--- | :--- |
| **Build Adapters** | Maven Invoker / Resolver & Gradle Tooling API | Module discovery, classpath resolution, compiling source project and verifying output slice. |
| **Bytecode Indexer** | **ASM** | Building the Program Graph, class/interface hierarchies, call graphs (including lambdas via `invokedynamic`), annotations, and JAR provenance. |
| **Source & Build Pruner** | **OpenRewrite (LST)** behind `SourcePruner` SPI | Lossless pruning of `.java` source files and structured editing of `pom.xml`, `build.gradle`, `settings.gradle`, XML, and YAML. |
| **CLI & Config** | Picocli + Jackson YAML | Parsing `java-slicer.yml`, CLI overrides, and user-facing diagnostics. |

---

## Internal Program Graph (IR)

The **Program Graph** decouples analysis from both ASM and OpenRewrite. Every node and edge carries **provenance metadata** so the tool can always explain *why* an element exists in the output slice.

### Node Types
- `ModuleNode` — A Maven/Gradle module within the workspace.
- `TypeNode` — Class, interface, enum, record, or annotation (tagged as `PROJECT` or `EXTERNAL`).
- `MethodNode` — Method, constructor (`<init>`), or static initializer (`<clinit>`), uniquely identified by JVM descriptor.
- `FieldNode` — Instance or static field.
- `ResourceNode` — Non-Java artifact (e.g., `application.properties`, MyBatis XML mapper, SQL script).
- `ArtifactNode` — External Maven/Gradle dependency (`groupId:artifactId:version`, scope).

### Edge Types
- **Structural:** `CONTAINS`, `EXTENDS`, `IMPLEMENTS`, `ENCLOSED_BY`, `DECLARED_IN_MODULE`, `PROVIDED_BY_ARTIFACT`.
- **Behavioral (Core Java):** `CALLS`, `READS_FIELD`, `WRITES_FIELD`, `INSTANTIATES`, `REFERENCES_TYPE`, `ANNOTATED_WITH`, `OVERRIDES`.
- **Framework-Implicit (Added by Plugins):** `DI_INJECTS`, `FRAMEWORK_ENTRYPOINT`, `MVC_LIFECYCLE_HOOK`, `JPA_MANAGES_ENTITY`, `JPA_ENTITY_RELATION`, `MYBATIS_MAPS_XML`, `RUNTIME_DEPENDENCY`.

---

## Conceptual Component Layout

```text
java-slicer
├── slicer-cli          # CLI entrypoint, YAML config loader, report printer
├── slicer-core         # Program Graph IR, Fixpoint Engine, Pipeline Orchestrator
├── slicer-build        # BuildToolAdapter SPI + Maven & Gradle implementations
├── slicer-index        # ASM bytecode scanner & JAR symbol-to-artifact indexer
├── slicer-prune        # SourcePruner SPI + OpenRewrite Java/Build/XML pruners
├── slicer-plugins-spi  # Public interfaces for framework resolver plugins
└── slicer-plugins      # Built-in plugins (spring-core, spring-mvc, spring-jpa, mybatis...)
```

---

## Key Architecture Decisions

### 1. Hybrid Analysis (ASM Bytecode + OpenRewrite AST)
- **Decision:** Use ASM on compiled bytecode for indexing and call-graph resolution, and OpenRewrite LST for pruning `.java` source files and build/config files.
- **Rationale:** Pure source-AST analysis struggles with complex generics, lambdas, cross-module type resolution, and annotation processors like **Lombok** and **MapStruct**. Compiled bytecode reflects the exact output of `javac` and annotation processors, while OpenRewrite preserves formatting/comments when rewriting source and natively handles Maven, Gradle, XML, and YAML.
- **Trade-off:** The target project must be compilable before slicing. We also wrap the Java AST pruner behind a `SourcePruner` interface so the rewriting engine remains replaceable (e.g., by Spoon) without touching the core graph engine.

### 2. Direct Member-Level Graph Reachability
- **Decision:** Perform reachability at the member (method/field) level in the Program Graph rather than slicing whole classes first and deleting dead methods afterward.
- **Rationale:** Slicing whole classes first pulls in transitive dependencies of uncalled methods ("dependency explosion"). Member-level reachability computes the minimal closure in one fixpoint pass while still supporting a `granularity: class` mode when broader retention is desired.

### 3. Preserve Original Build System, Runtime, and Module Layout
- **Decision:** Output projects keep their original Maven or Gradle build files (pruned), multi-module directory hierarchy (pruned to active modules), Java version, and framework bootstrap class (e.g., `@SpringBootApplication`).
- **Rationale:** Preserving build and runtime parity maximizes the chance that the extracted slice builds and boots identically to the original project without inventing a synthetic runtime harness.

### 4. Pluggable Framework Resolver SPI
- **Decision:** Keep all framework knowledge (Spring, JPA, MyBatis, Jackson, etc.) out of `slicer-core` and implement it as pluggable resolvers that add edges to the Program Graph.
- **Rationale:** Enterprise Java stacks vary widely. Isolating framework semantics into plugins keeps the core slicing algorithm clean, testable, and extensible.

### 5. `COPY_ALL` Resource Strategy for MVP
- **Decision:** Copy `src/main/resources` wholesale for retained modules in v1, deferring selective resource/view/config slicing to a later phase.
- **Rationale:** Backend slicing (e.g., extracting a microservice from Spring PetClinic) depends heavily on configs, SQL schemas, and i18n bundles; copying resources avoids brittle false negatives in MVP while keeping the `ResourceStrategy` pluggable for future selective slicing.
