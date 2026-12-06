# Framework Plugins Architecture

Enterprise Java applications rely heavily on runtime wiring—dependency injection, classpath scanning, dynamic proxies, reflection, and XML descriptors. Pure Java call-graph analysis cannot see these connections.

`java-slicer` solves this through a **Framework Plugin SPI** (`slicer-plugins-spi`) that augments the Program Graph during indexing, fixpoint expansion, pruning, and dependency resolution.

---

## 1. Plugin SPI Lifecycle

Every framework plugin implements a small set of lifecycle hooks invoked by the pipeline:

```mermaid
flowchart LR
    I["1. onIndex(ProjectContext, Graph)"] --> S["2. provideSeedNodes(Graph, Config)"]
    S --> E["3. onNodeReachable(Node, Graph, Worklist)"]
    E --> P["4. onPrune(KeepSet, PruneContext)"]
    P --> D["5. claimRuntimeDependencies(KeepSet, BuildModel)"]
```

| Hook | Purpose | Example |
| :--- | :--- | :--- |
| `onIndex` | Scan project bytecode and resources to build framework-specific lookup tables before slicing starts. | Index all Spring `@Component` / `@Bean` definitions, or parse MyBatis XML `<mapper>` files. |
| `provideSeedNodes` | Add framework bootstrap seeds when configured. | Add `@SpringBootApplication` main class + `@Configuration` entrypoints. |
| `onNodeReachable` | React whenever a node enters `KeepSet` and enqueue implicit targets with provenance edges. | When a `@Controller` method is reached, enqueue its `@InitBinder` & `@ModelAttribute` methods. |
| `onPrune` | Guide AST/resource pruning for framework-specific invariants. | Keep required `@Bean` factory methods; prune unused XML `<select>` blocks (v2). |
| `claimRuntimeDependencies` | Protect runtime-only Maven/Gradle dependencies required by retained framework features. | Keep `spring-boot-starter-web`, `spring-boot-starter-data-jpa`, and JDBC drivers. |

---

## 2. v1 Built-in Plugins (MVP — Spring PetClinic Benchmark)

The v1 plugin suite is specifically designed to slice real Spring Boot applications, benchmarked against **[Spring PetClinic](https://github.com/spring-projects/spring-petclinic)**.

### 2.1 Spring Core & DI Plugin (`spring-core`)
Handles inversion of control and Spring Boot application startup.

* **Indexing (`onIndex`):**
  * Discovers all stereotype beans (`@Component`, `@Service`, `@Repository`, `@Controller`, `@RestController`, `@Configuration`).
  * Indexes `@Bean` factory methods inside `@Configuration` classes along with their return types, bean names, `@Qualifier`, `@Primary`, and `@Profile` metadata.
  * Detects `@SpringBootApplication` / `@EnableAutoConfiguration` / `@ComponentScan` bootstrap classes.
* **Seed Provision (`provideSeedNodes`):**
  * When `frameworks.spring.keepEntrypoint: true`, seeds the `@SpringBootApplication` class and its `main(String[])` method so the sliced app remains directly runnable via `mvn spring-boot:run` / `gradle bootRun`.
* **Injection Resolution (`onNodeReachable`):**
  * When a retained field or constructor/setter parameter is injected (`@Autowired`, `@Inject`, `@Resource`, or Spring implicit single-constructor injection):
    1. Resolves candidate beans matching the declared type (including generic type parameters like `List<Validator>` or `Map<String, Strategy>`).
    2. Applies narrowing rules in order: `@Qualifier` → active `frameworks.spring.profiles` → `@Primary` → `@ConditionalOnProperty` (when resolvable from `application.properties`/`application.yml`).
    3. If multiple candidates still remain, applies `slicing.ambiguousImplementations` (`all`, `filter-by-profile`, or `fail`) and records a warning in `slice-report.md`.
    4. Enqueues the resolved bean's class, matching `@Bean` factory method (if Java-configured), and `@PostConstruct`/`@PreDestroy` lifecycle methods with edge `DI_INJECTS`.
* **Configuration Classes:**
  * `@Configuration` classes are pruned at the `@Bean` method level—only `@Bean` methods producing beans actually consumed by the slice (or global infrastructure beans like `WebMvcConfigurer` / `JCacheManagerCustomizer`) are retained.

### 2.2 Spring MVC Plugin (`spring-mvc`)
Handles implicit web-layer hooks that are never directly invoked from Java code.

* **Controller Lifecycle Hooks (`onNodeReachable`):**
  * When any handler method (`@RequestMapping`, `@GetMapping`, `@PostMapping`, `@PutMapping`, `@DeleteMapping`, `@PatchMapping`) on a `@Controller` or `@RestController` becomes reachable, automatically marks as reachable on the same controller (and its superclasses):
    * `@InitBinder` methods (e.g., PetClinic's `OwnerController#setAllowedFields` and `PetController#initPetBinder`, which registers `PetValidator`).
    * `@ModelAttribute` methods (e.g., PetClinic's `findOwner` / `populatePetTypes`), which Spring MVC invokes before every handler method.
    * `@ExceptionHandler` methods defined on the controller.
* **Global Web Components (when `keepGlobalWebComponents: true`):**
  * Retains global web infrastructure components discovered via component scanning that intercept or bind requests:
    * `Formatter<T>` / `Converter<S, T>` beans (e.g., PetClinic's `PetTypeFormatter`) when their target domain type `T` is reachable in the slice.
    * `@ControllerAdvice` / `@RestControllerAdvice` classes.
    * `WebMvcConfigurer` implementations (e.g., PetClinic's `WebConfiguration`), `HandlerInterceptor`, and `Filter` beans.
* **Runtime Dependencies:** Claims `spring-boot-starter-web` / `spring-webmvc` and template/JSON runtime starters present in the source build.

### 2.3 Spring Data JPA & Hibernate Plugin (`spring-jpa`)
Handles runtime-generated repository proxies and ORM entity graphs.

* **Repository Proxies (`onNodeReachable`):**
  * Detects interfaces extending `Repository<T, ID>`, `CrudRepository<T, ID>`, `PagingAndSortingRepository<T, ID>`, or `JpaRepository<T, ID>` (e.g., PetClinic's `OwnerRepository`).
  * Recognizes that these interfaces have **no Java implementation class in source code**—does not report them as missing implementations.
  * Extracts the managed entity type `T` and ID type `ID` from generic type arguments and marks them reachable (`JPA_MANAGES_ENTITY`).
  * Inspects `@Query` (JPQL/SQL) and projection interfaces/DTOs returned by reachable repository methods to mark referenced DTO constructors and entity fields reachable.
* **Entity Graph Closure (`followEntityRelations: true`):**
  * When an `@Entity`, `@MappedSuperclass`, or `@Embeddable` class becomes reachable:
    * Keeps its full `@MappedSuperclass` inheritance chain (e.g., PetClinic's `Owner -> Person -> BaseEntity` and `Pet -> NamedEntity -> BaseEntity`).
    * Retains the no-arg constructor (required by Hibernate) and persistent fields/getters/setters mapped to columns.
    * Follows JPA relationship annotations (`@OneToMany`, `@ManyToOne`, `@OneToOne`, `@ManyToMany`, `@Embedded`) to enqueue target entities (`JPA_ENTITY_RELATION`) so Hibernate's `EntityManagerFactory` validates cleanly at startup.
    * Keeps referenced `@Convert` / `AttributeConverter` classes and `@EntityListeners`.
* **Runtime Dependencies:** Claims `spring-boot-starter-data-jpa`, Hibernate, and active JDBC drivers (`h2`, `mysql`, `postgresql`, etc.).

### 2.4 Spring Caching & Bean Validation Plugin (`spring-common-extras`)
* **Caching:** When `@Cacheable` / `@CacheEvict` / `@CachePut` appears on a reachable method, retains `@EnableCaching` and `CacheManager` / `JCacheManagerCustomizer` configuration beans (e.g., PetClinic's `CacheConfiguration`).
* **Validation:** When `@Valid` / `@Validated` appears on a reachable parameter or DTO, retains custom `ConstraintValidator` implementations referenced by `@Constraint(validatedBy = ...)` annotations on reachable fields.

---

## 3. Planned Plugins (v2+)

The same Plugin SPI extends cleanly to other common Java enterprise frameworks:

### 3.1 MyBatis Plugin (`mybatis`)
* **`onIndex`:** Parses MyBatis XML mapper files (`<mapper namespace="...">`) using OpenRewrite XML LST, indexing statement IDs (`<select>`, `<insert>`, `<update>`, `<delete>`), `<resultMap>` types, `<sql>` fragments, and `<include refid="...">` references. Also detects `@Mapper` and `@MapperScan`.
* **`onNodeReachable`:** When a mapper interface method `OrderMapper#findById` becomes reachable:
  * Marks the matching XML file and statement `<select id="findById">` reachable (`MYBATIS_MAPS_XML`).
  * Follows `resultType`, `parameterType`, `<resultMap type="...">`, `<association>`, `<collection>`, and `<include refid="...">` references back into Java domain classes and other XML fragments.
* **`onPrune`:** In selective resource mode, prunes unused SQL statements and `<resultMap>` blocks from copied XML mappers while keeping only the statements used by the slice.

### 3.2 Jackson / Serialization Plugin (`jackson`)
* Follows `@JsonSubTypes` (polymorphic DTO subclasses), `@JsonSerialize(using = ...)`, `@JsonDeserialize(using = ...)`, and custom `Module` registrations.
* Preserves getters/setters/constructors/fields needed for JSON serialization on any DTO crossing a `@RestController` boundary.

### 3.3 Spring AOP & Events Plugin (`spring-aop-events`)
* Matches `@Aspect` pointcut expressions (`@Before`, `@After`, `@Around`, `@Pointcut`) against reachable methods and pulls in matching advice classes.
* Links `ApplicationEventPublisher#publishEvent(EventType)` call sites to `@EventListener` / `@TransactionalEventListener` methods listening for `EventType`.

### 3.4 Additional Ecosystem Plugins
* **MapStruct:** Links `@Mapper(uses = {...})` helper mappers and ensures generated implementations remain valid after pruning.
* **Spring Security:** Optionally keeps `SecurityFilterChain` / `UserDetailsService` beans (or disables/stubs security in microservice extraction mode if configured).
* **CDI / Jakarta EE / Quarkus / Micronaut:** Alternative DI container resolvers plugging into the same `DI_INJECTS` graph edge model.
