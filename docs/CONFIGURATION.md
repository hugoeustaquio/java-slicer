# Configuration & CLI Specification

`java-slicer` is driven by a declarative YAML configuration file (default: `java-slicer.yml`) so slicing specs can be version-controlled, reviewed, and reused in CI pipelines.

---

## 1. Full YAML Schema Example

```yaml
version: 1

project:
  source: ./path/to/spring-petclinic
  output: ./out/petclinic-owners-slice
  buildTool: auto                # auto | maven | gradle
  javaHome: null                 # optional override; defaults to JAVA_HOME / current JVM

cutpoints:
  - org.springframework.samples.petclinic.owner.OwnerController#processFindForm(int, Owner, BindingResult, Model)
  - org.springframework.samples.petclinic.owner.OwnerController#showOwner(int)

slicing:
  granularity: method            # method | class
  pruneUnusedFields: true
  pruneConstructorParams: true
  preserveModuleStructure: true
  ambiguousImplementations: all  # all | filter-by-profile | fail
  includeTests: false            # v1 default: false (future: slice matching tests)

build:
  compileSourceIfNeeded: true    # runs build tool compile on source project before ASM indexing
  pruneDependencies: true        # remove unused Maven/Gradle dependencies
  keepRuntimeScopeDeps: true     # protect runtime/runtimeOnly dependencies (JDBC drivers, loggers, etc.)
  keepDependencies: []           # explicit allowlist, e.g. ["com.h2database:h2"]

resources:
  strategy: copy_all             # copy_all (MVP) | selective (future)
  excludePatterns: []            # optional globs to omit, e.g. ["static/images/**"]

frameworks:
  spring:
    enabled: true
    profiles: [default]
    keepEntrypoint: true          # retains @SpringBootApplication main class
    keepGlobalWebComponents: true # Formatter, Converter, @ControllerAdvice, WebMvcConfigurer, Filters
  jpa:
    enabled: true
    followEntityRelations: true
  mybatis:
    enabled: false                # planned v2 plugin
  jackson:
    enabled: false                # planned v2 plugin

verification:
  compileOutput: true            # runs mvn/gradle compile on output directory after slicing
  generateReport: true           # writes slice-report.md in output root
```

---

## 2. Field Reference

### `project`
| Field | Type | Default | Description |
| :--- | :--- | :--- | :--- |
| `source` | `string` (required) | — | Path to the target Java project root (supports env var interpolation like `${PROJECT_DIR}`). |
| `output` | `string` (required) | — | Target directory where the sliced project will be written. |
| `buildTool` | `enum` | `auto` | `auto` detects `pom.xml` vs `build.gradle`/`build.gradle.kts` (if both exist, prefers Maven unless specified). |
| `javaHome` | `string` | `null` | Optional JDK path used when invoking Maven/Gradle compilation and verification. |

### `cutpoints`
A non-empty list of entrypoints to slice from. Single-cutpoint shorthand (`cutpoint: ...`) is also accepted and normalized into a 1-element list.

#### Cutpoint Syntax
The `#` separator cleanly distinguishes the type FQN from the member name (avoiding ambiguity with nested classes or package names):

| Granularity | Syntax Example | Behavior |
| :--- | :--- | :--- |
| **Specific Method (overloaded)** | `com.acme.OrderService#create(String, int)` | Matches exact method signature. Parameter types may be simple names (`Owner`) if unambiguous, or FQNs (`com.acme.Owner`). |
| **Method (non-overloaded)** | `com.acme.OrderService#create` | Matches method by name; fails with candidates if overloaded. |
| **Nested Class Method** | `com.acme.Outer$Inner#run()` | Uses `$` for inner/nested classes (matches JVM naming). |
| **Whole Class** | `com.acme.OrderController` | Seeds all public/handler methods on `OrderController`. |
| **Whole Package** | `com.acme.owner.*` | Seeds all classes directly inside `com.acme.owner` (use `**` for subpackages). |

*Generics note:* Parameter types in cutpoint signatures use erased Java types (e.g., `List` instead of `List<String>`) to align with JVM method descriptors.

### `slicing`
| Field | Type | Default | Description |
| :--- | :--- | :--- | :--- |
| `granularity` | `method \| class` | `method` | `method` prunes uncalled methods & unused fields inside kept classes; `class` retains whole kept classes. |
| `pruneUnusedFields` | `boolean` | `true` | Removes fields not read/written by any kept member (only active when `granularity: method`). |
| `pruneConstructorParams` | `boolean` | `true` | Removes injected constructor parameters only assigned to pruned fields (prevents Spring from wiring unused beans). |
| `preserveModuleStructure` | `boolean` | `true` | Keeps original multi-module directory hierarchy, pruning unused modules from aggregator files. |
| `ambiguousImplementations` | `all \| filter-by-profile \| fail` | `all` | Strategy when an interface/supertype call has multiple unresolved concrete implementations. |

### `build`, `resources`, `frameworks`, `verification`
- **`build.pruneDependencies`:** When `true`, prunes unused dependencies from `pom.xml` / `build.gradle` while honoring `keepRuntimeScopeDeps`, framework plugin claims, and `keepDependencies`.
- **`resources.strategy`:** `copy_all` copies each retained module's resource directories verbatim (MVP default). Future `selective` mode delegates resource filtering to framework plugins.
- **`verification.compileOutput`:** Executes compilation on the sliced project via the original build tool and reports pass/fail status.

---

## 3. CLI Usage

```bash
# Run using a YAML configuration file
java-slicer slice -c java-slicer.yml

# Override output directory or enable dry-run (analyzes and prints report without writing files)
java-slicer slice -c java-slicer.yml --output ./out/preview --dry-run

# Validate configuration and resolve cutpoints without slicing
java-slicer validate -c java-slicer.yml

# Inspect why a specific class or dependency was included in the last slice
java-slicer explain -c java-slicer.yml --target org.springframework.samples.petclinic.owner.PetTypeFormatter
```

---

## 4. Slice Report (`slice-report.md`)

When `verification.generateReport: true`, `java-slicer` emits a `slice-report.md` in the output directory containing:

1. **Summary Metrics:** Original vs. sliced counts for modules, `.java` files, methods, lines of code, and Maven/Gradle dependencies (percentage reduction).
2. **Verification Result:** Build command executed, exit status, and any compiler diagnostics.
3. **Provenance Trace:** Shortest path from a cutpoint (or framework seed) explaining *why* every retained class and external dependency was included (e.g., `OwnerController#processFindForm -> [CALLS] OwnerRepository#findByLastNameStartingWith -> [JPA_MANAGES_ENTITY] Owner -> [JPA_ENTITY_RELATION] Pet`).
4. **Warnings & Ambiguities:** Ambiguous interface implementations, reflection calls detected (`Class.forName`, `Method.invoke`), or skipped constructor parameter prunings requiring human review.
