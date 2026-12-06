# Slicing Engine Design

This document details how `java-slicer` computes the minimal reachable closure from user cutpoints, prunes retained Java source files without breaking compilation, and slices multi-module Maven/Gradle build files.

---

## 1. Cutpoint Resolution

Users specify one or more cutpoints in `java-slicer.yml` (see [CONFIGURATION.md](CONFIGURATION.md)).

1. Each cutpoint string (e.g., `com.example.OwnerController#processFindForm(int, Owner, BindingResult, Model)`) is matched against indexed `MethodNode`s (or `TypeNode`s if a whole class/package is specified).
2. Overloaded methods are disambiguated using parameter types (accepting either simple names when unambiguous or fully qualified names, matched against JVM descriptors).
3. Resolved nodes are pushed into the **worklist** as `SEED` nodes.

---

## 2. Direct Member-Level Reachability (Fixpoint Algorithm)

The engine operates on a worklist until no new nodes are marked `REACHABLE`:

```mermaid
flowchart TD
    Seed["Initialize worklist with Cutpoints\n+ Enabled Framework Entrypoints"] --> Pop["Pop next node N"]
    Pop --> Core["Core Java Expansion\n(calls, fields, types, anchors)"]
    Core --> Plugins["Invoke Framework Plugins\nonNodeReachable(N)"]
    Plugins --> Enqueue["Enqueue newly discovered nodes\nwith provenance edge"]
    Enqueue --> Check{"Worklist empty?"}
    Check -- No --> Pop
    Check -- Yes --> Finalize["Produce KeepSet\n(Modules, Types, Members, Artifacts)"]
```

### Core Java Expansion Rules

When a **`MethodNode M`** (declared on class `C`) becomes reachable:
1. Mark `C` as reachable (which triggers `C`'s **structural anchors** below).
2. Follow all outgoing edges from `M`:
   - `CALLS`: Target methods invoked via `invokevirtual`, `invokestatic`, `invokespecial`, `invokeinterface`, and `invokedynamic` (lambdas & method references).
   - `READS_FIELD` / `WRITES_FIELD`: Accessed fields (and their declaring types + field type signatures).
   - `INSTANTIATES`: Target classes and constructors invoked via `new`.
   - `REFERENCES_TYPE`: Parameter types, return type, generic type arguments, thrown exceptions, `catch` block types, `instanceof`/cast targets, class literals (`Foo.class`), and method/parameter annotations.
3. **Polymorphic Dispatch (`invokeinterface` / `invokevirtual`):**
   - If `M` calls `TargetType#foo()`, mark `TargetType#foo()` reachable.
   - Consult the class hierarchy index for concrete implementations/subtypes of `TargetType` that override `foo()`.
   - Apply the configured **ambiguity policy** and active **Framework Plugins** (e.g., Spring DI narrows an `@Autowired` interface down to matching beans rather than pulling in every unrelated test stub or inactive profile implementation).

When a **`TypeNode C`** becomes reachable, mark its **Structural Anchors**:
- Superclass (`EXTENDS`) and implemented interfaces (`IMPLEMENTS`) up to `java.lang.Object`.
- Enclosing outer class (`ENCLOSED_BY`) if `C` is a nested/inner class.
- Class-level annotations (`ANNOTATED_WITH`) and annotation attribute values (e.g., class references inside `@Import(...)` or `@JsonSubTypes(...)`).
- Static initializer (`<clinit>`) and any static final constants referenced.
- Constructors (`<init>`) required to instantiate `C` (see Constructor Pruning below).
- Enum constants if `C` is an `enum` (or selectively kept constants in advanced modes; keeping all enum values by default avoids subtle `values()`/`switch` breakage).

When a **`FieldNode F`** becomes reachable:
- Mark `F`'s declared type, generic type arguments, annotations, and initializer expressions (if initialized inline or in `<init>`/`<clinit>`).

---

## 3. Source-Level AST Pruning Rules

Once the `KeepSet` is finalized, the `SourcePruner` (backed by OpenRewrite LST) transforms every retained `.java` file.

### Granularity Modes
- **`method` (Default):** Retain only classes with at least one reachable member/reference, then prune unkept members inside those classes.
- **`class`:** Retain entire `.java` files for every reachable `TypeNode` (no intra-class method/field deletion; useful as a safe fallback or diagnostic baseline).

### Intra-Class Pruning Steps (in `method` mode)
1. **Delete Unkept Methods:** Remove methods not present in `KeepSet`.
2. **Delete Unreferenced Fields:** Remove fields not present in `KeepSet`.
3. **Prune Constructor Injection Parameters (Optional, enabled by default):**
   - In Spring applications, services/controllers commonly use constructor injection:
     ```java
     public OwnerController(OwnerRepository owners, ClinicService clinic) {
         this.owners = owners;
         this.clinic = clinic;
     }
     ```
   - If `clinic` is only used by pruned methods, keeping `clinic` in the constructor forces Spring to wire `ClinicService` at startup (dragging its entire dependency subtree back into the slice).
   - **Rule:** If a constructor parameter is assigned *only* to a pruned field (and has no other reads inside the constructor body), remove the parameter and its assignment statement, and update any internal `new` / `super(...)` call sites in the slice (or skip pruning if the constructor is called externally with fixed arguments).
   - **Re-convergence:** Because removing unused constructor parameters can make previously reachable bean types unnecessary, constructor parameter analysis runs as part of the fixpoint loop before emitting code.
4. **Interface & Override Consistency:**
   - **Internal interfaces** (defined in the target project): Unkept methods are pruned from both the interface and its implementing classes.
   - **External interfaces / abstract superclasses** (from JDK or third-party JARs, e.g., `Formatter<T>`, `Validator`, `Serializable`): Required abstract methods *cannot* be deleted without causing a compile error. They are automatically retained as structural anchors (or flagged if their body was never reached).
   - **Lombok & Annotation Processors:** Because ASM sees generated bytecode (e.g., getters from `@Data` or constructors from `@RequiredArgsConstructor`), the pruner maps generated bytecode symbols back to the source fields/annotations that produced them so required fields and Lombok annotations are never mistakenly stripped.
5. **Clean Unused Imports:** Remove imports that are no longer referenced by any surviving AST node in the compilation unit.

---

## 4. Multi-Module Preservation & Pruning

When the source project is multi-module (Maven `<modules>` or Gradle `settings.gradle`):

1. **Module KeepSet:** A module is kept if it contains at least one retained `TypeNode` or `ResourceNode`, or if it is an ancestor aggregator/parent POM needed by a kept module.
2. **Directory Parity:** Kept modules preserve their original relative paths (e.g., `services/orders`, `libs/domain`).
3. **Aggregator Updates:**
   - **Maven:** Root and intermediate `pom.xml` files have `<modules>` pruned to list only kept child modules.
   - **Gradle:** `settings.gradle` / `settings.gradle.kts` has `include(...)` statements pruned to kept subprojects.
4. **Inter-Module Dependencies:** Kept module POMs/Gradle scripts drop `<dependency>` / `implementation project(':...')` entries pointing to pruned sibling modules.

---

## 5. Build File & Dependency Pruning

Pruning external dependencies (`pom.xml` / `build.gradle`) is trickier than pruning Java imports because many enterprise dependencies are used only at runtime.

### Step A: Direct & Compile-Time Attribution
- Every `EXTERNAL` `TypeNode` in `KeepSet` is mapped via the JAR symbol index to the exact `ArtifactNode` (`groupId:artifactId`) that provides it.
- Using the resolved dependency tree from Maven/Gradle, `java-slicer` traces each needed `ArtifactNode` back to the **declared dependency** in the module's build file that introduced it (preserving BOMs, `<dependencyManagement>`, version catalogs `libs.versions.toml`, and Spring Boot starters rather than exploding them into dozens of raw transitive JARs).

### Step B: Runtime-Only Dependency Retention
Dependencies never directly imported in Java source code—such as JDBC drivers (`h2`, `postgresql`), logging backends (`logback-classic`), Spring Boot auto-configuration starters (`spring-boot-starter-web`, `spring-boot-starter-data-jpa`), and bytecode enhancers—must not be blindly deleted.

`java-slicer` protects them via three mechanisms:
1. **Scope-Based Protection:** Retain dependencies explicitly declared with `runtime` / `runtimeOnly` scope (configurable).
2. **Framework Plugin Claims:** Active plugins explicitly claim required runtime starters/artifacts (e.g., if `spring-mvc` detects a kept `@Controller`, it retains `spring-boot-starter-web`; if `spring-jpa` detects a kept `@Entity`, it retains `spring-boot-starter-data-jpa` and active datasource/driver dependencies).
3. **User Allowlist (`keepDependencies`):** Users can explicitly pin extra `groupId:artifactId` patterns in `java-slicer.yml`.

### Step C: Safe Fallback Mode
If dependency pruning causes a compile or boot failure on complex build scripts (e.g., highly dynamic Groovy `build.gradle`), users can toggle `build.pruneDependencies: false` to keep original dependency declarations while still slicing all Java source code.
