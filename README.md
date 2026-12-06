# java-slicer

Extract a minimal, compilable, and runnable Java project (vertical slice) from a larger Maven or Gradle codebase by specifying one or more cutpoints (package, class, and method signatures).

Designed primarily for **microservice extraction**, and equally useful for accelerating static analysis tooling or shrinking enterprise codebases for AI context windows.

## How It Works (High Level)

`java-slicer` uses a **hybrid static analysis pipeline**:
1. **Build Integration (Maven & Gradle):** Resolves modules, source/resource roots, Java version, and compiled classpath.
2. **Semantic Indexing (ASM Bytecode):** Builds a compiler-accurate **Program Graph** from bytecode (handling generics, lambdas, Lombok/MapStruct output, and JAR provenance).
3. **Fixpoint Graph Expansion + Framework Plugins:** Computes member-level reachability from your cutpoints while pluggable framework resolvers inject implicit runtime edges (Spring DI, Spring MVC, Spring Data JPA, and later MyBatis, Jackson, AOP).
4. **AST & Build Pruning (OpenRewrite):** Losslessly prunes uncalled methods, unused fields/constructor params, unused modules, and unused dependencies while preserving original build tools, module layout, and runtime startup.
5. **Verification & Reporting:** Compiles the sliced output with its native build tool and generates a `slice-report.md` with dependency provenance.

## Example Configuration (`java-slicer.yml`)

```yaml
version: 1

project:
  source: ./path/to/spring-petclinic
  output: ./out/petclinic-owners-slice
  buildTool: auto

cutpoints:
  - org.springframework.samples.petclinic.owner.OwnerController#processFindForm(int, Owner, BindingResult, Model)
  - org.springframework.samples.petclinic.owner.OwnerController#showOwner(int)

slicing:
  granularity: method
  pruneUnusedFields: true
  pruneConstructorParams: true
  preserveModuleStructure: true

resources:
  strategy: copy_all

frameworks:
  spring:
    enabled: true
    keepEntrypoint: true
  jpa:
    enabled: true
    followEntityRelations: true

verification:
  compileOutput: true
  generateReport: true
```

## Documentation

* [Architecture](docs/ARCHITECTURE.md) — System overview, 5-stage pipeline, Hybrid (ASM + OpenRewrite) stack, Program Graph IR, and key architecture decisions.
* [Slicing Engine](docs/SLICING_ENGINE.md) — Member-level reachability algorithm, structural anchors, constructor/field pruning, multi-module preservation, and dependency pruning.
* [Framework Plugins](docs/FRAMEWORK_PLUGINS.md) — Plugin SPI lifecycle, v1 Spring Boot / MVC / Data JPA rules (benchmarked on Spring PetClinic), and v2+ plugins (MyBatis, Jackson, AOP).
* [Configuration & CLI](docs/CONFIGURATION.md) — Full `java-slicer.yml` schema, cutpoint signature syntax, CLI commands, and `slice-report.md` format.
* [Roadmap](docs/ROADMAP.md) — Phased implementation plan and Spring PetClinic MVP acceptance criteria.
