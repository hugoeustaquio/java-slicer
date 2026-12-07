package com.javaslicer.cli;

import com.javaslicer.config.SlicerConfig;
import com.javaslicer.core.SlicePipeline;
import com.javaslicer.index.AsmBytecodeIndexer;
import com.javaslicer.plugins.spring.SpringCommonExtrasPlugin;
import com.javaslicer.plugins.spring.SpringCorePlugin;
import com.javaslicer.plugins.spring.SpringJpaPlugin;
import com.javaslicer.plugins.spring.SpringMvcPlugin;
import com.javaslicer.prune.CopyAllResourceStrategy;
import com.javaslicer.prune.OpenRewriteSourcePruner;
import com.javaslicer.spi.BuildToolAdapter;
import com.javaslicer.spi.ProjectModel;
import com.javaslicer.spi.VerificationResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class EndToEndSlicingTest {

    @Test
    void slicesMethodsFieldsAndInjectedConstructorParamsAndRecompiles(@TempDir Path tempDir) throws Exception {
        Path srcProject = tempDir.resolve("source-app");
        Path outProject = tempDir.resolve("sliced-app");

        writeJava(srcProject, "com/acme/OrderService.java", """
                package com.acme;
                public interface OrderService {
                    String create(String item);
                    void cancel(int id);
                }
                """);

        writeJava(srcProject, "com/acme/OrderServiceImpl.java", """
                package com.acme;
                public class OrderServiceImpl implements OrderService {
                    private final String prefix = "ORD-";
                    private final int unusedCounter = 42;

                    @Override
                    public String create(String item) {
                        return prefix + item;
                    }

                    @Override
                    public void cancel(int id) {
                        System.out.println("cancel " + id + unusedCounter);
                    }
                }
                """);

        writeJava(srcProject, "com/acme/BillingService.java", """
                package com.acme;
                public class BillingService {
                    public void refund(int id) {
                        System.out.println("refund " + id);
                    }
                }
                """);

        writeJava(srcProject, "com/acme/UnusedReport.java", """
                package com.acme;
                public class UnusedReport {
                    public String generate() {
                        return "report";
                    }
                }
                """);

        writeJava(srcProject, "com/acme/OrderController.java", """
                package com.acme;

                import com.acme.BillingService;
                import com.acme.OrderService;

                public class OrderController {
                    private final OrderService orders;
                    private final BillingService billing;

                    public OrderController(OrderService orders, BillingService billing) {
                        this.orders = orders;
                        this.billing = billing;
                    }

                    public String createOrder(String item) {
                        return orders.create(item);
                    }

                    public void refundOrder(int id) {
                        billing.refund(id);
                    }
                }
                """);

        Path resFile = srcProject.resolve("src/main/resources/application.properties");
        Files.createDirectories(resFile.getParent());
        Files.writeString(resFile, "app.name=orders\n");

        SlicerConfig config = new SlicerConfig();
        config.getProject().setSource(srcProject.toString());
        config.getProject().setOutput(outProject.toString());
        config.setCutpoints(List.of("com.acme.OrderController#createOrder(String)"));
        config.getSlicing().setGranularity("method");
        config.getSlicing().setPruneUnusedFields(true);
        config.getSlicing().setPruneConstructorParams(true);
        config.getVerification().setCompileOutput(true);
        config.getVerification().setGenerateReport(true);

        SlicePipeline pipeline = createJavacPipeline();
        SlicePipeline.SliceResult result = pipeline.execute(config, false);

        assertTrue(result.verification().success(), "Sliced project must compile cleanly:\n" + result.verification().output());

        Set<String> kept = result.keepSet().keptProjectTypeFqns(result.graph());
        assertTrue(kept.contains("com.acme.OrderController"));
        assertTrue(kept.contains("com.acme.OrderService"));
        assertTrue(kept.contains("com.acme.OrderServiceImpl"));
        assertFalse(kept.contains("com.acme.BillingService"), "BillingService should be pruned after constructor param pruning");
        assertFalse(kept.contains("com.acme.UnusedReport"), "UnusedReport should be pruned");

        String prunedController = Files.readString(outProject.resolve("src/main/java/com/acme/OrderController.java"));
        assertTrue(prunedController.contains("createOrder"));
        assertFalse(prunedController.contains("refundOrder"), "Uncalled method should be pruned");
        assertFalse(prunedController.contains("BillingService"), "Unused BillingService field/param/import should be pruned");

        String prunedImpl = Files.readString(outProject.resolve("src/main/java/com/acme/OrderServiceImpl.java"));
        assertTrue(prunedImpl.contains("create"));
        assertFalse(prunedImpl.contains("cancel"), "Uncalled impl method should be pruned");
        assertFalse(prunedImpl.contains("unusedCounter"), "Unused field should be pruned");

        assertTrue(Files.isRegularFile(outProject.resolve("src/main/resources/application.properties")));
        assertTrue(Files.isRegularFile(outProject.resolve("slice-report.md")));
    }

    @Test
    void slicesPetClinicStyleSpringBootMvcJpaProject(@TempDir Path tempDir) throws Exception {
        Path srcProject = tempDir.resolve("petclinic-mini");
        Path outProject = tempDir.resolve("petclinic-mini-slice");

        // Minimal framework annotation/interface stubs matching Spring & Jakarta JPA FQNs
        writeJava(srcProject, "org/springframework/boot/autoconfigure/SpringBootApplication.java", """
                package org.springframework.boot.autoconfigure;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface SpringBootApplication {}
                """);
        writeJava(srcProject, "org/springframework/stereotype/Controller.java", """
                package org.springframework.stereotype;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface Controller {}
                """);
        writeJava(srcProject, "org/springframework/stereotype/Component.java", """
                package org.springframework.stereotype;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface Component {}
                """);
        writeJava(srcProject, "org/springframework/web/bind/annotation/GetMapping.java", """
                package org.springframework.web.bind.annotation;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface GetMapping { String value() default ""; }
                """);
        writeJava(srcProject, "org/springframework/web/bind/annotation/InitBinder.java", """
                package org.springframework.web.bind.annotation;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface InitBinder {}
                """);
        writeJava(srcProject, "org/springframework/web/bind/annotation/ModelAttribute.java", """
                package org.springframework.web.bind.annotation;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface ModelAttribute { String value() default ""; }
                """);
        writeJava(srcProject, "org/springframework/format/Formatter.java", """
                package org.springframework.format;
                public interface Formatter<T> {
                    String print(T object);
                    T parse(String text);
                }
                """);
        writeJava(srcProject, "org/springframework/data/jpa/repository/JpaRepository.java", """
                package org.springframework.data.jpa.repository;
                public interface JpaRepository<T, ID> {
                    T findById(ID id);
                }
                """);
        writeJava(srcProject, "jakarta/persistence/Entity.java", """
                package jakarta.persistence;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface Entity {}
                """);
        writeJava(srcProject, "jakarta/persistence/MappedSuperclass.java", """
                package jakarta.persistence;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface MappedSuperclass {}
                """);
        writeJava(srcProject, "jakarta/persistence/OneToMany.java", """
                package jakarta.persistence;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface OneToMany {}
                """);
        writeJava(srcProject, "jakarta/persistence/ManyToOne.java", """
                package jakarta.persistence;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                public @interface ManyToOne {}
                """);

        // Application code mirroring Spring PetClinic domain
        writeJava(srcProject, "com/petclinic/PetClinicApplication.java", """
                package com.petclinic;
                import org.springframework.boot.autoconfigure.SpringBootApplication;
                @SpringBootApplication
                public class PetClinicApplication {
                    public static void main(String[] args) {}
                }
                """);
        writeJava(srcProject, "com/petclinic/model/BaseEntity.java", """
                package com.petclinic.model;
                import jakarta.persistence.MappedSuperclass;
                @MappedSuperclass
                public class BaseEntity {
                    private Integer id;
                    public Integer getId() { return id; }
                    public void setId(Integer id) { this.id = id; }
                }
                """);
        writeJava(srcProject, "com/petclinic/owner/PetType.java", """
                package com.petclinic.owner;
                import com.petclinic.model.BaseEntity;
                import jakarta.persistence.Entity;
                @Entity
                public class PetType extends BaseEntity {
                    private String name;
                    public String getName() { return name; }
                    public void setName(String name) { this.name = name; }
                }
                """);
        writeJava(srcProject, "com/petclinic/owner/Pet.java", """
                package com.petclinic.owner;
                import com.petclinic.model.BaseEntity;
                import jakarta.persistence.Entity;
                import jakarta.persistence.ManyToOne;
                @Entity
                public class Pet extends BaseEntity {
                    @ManyToOne
                    private PetType type;
                    public PetType getType() { return type; }
                    public void setType(PetType type) { this.type = type; }
                }
                """);
        writeJava(srcProject, "com/petclinic/owner/Owner.java", """
                package com.petclinic.owner;
                import com.petclinic.model.BaseEntity;
                import jakarta.persistence.Entity;
                import jakarta.persistence.OneToMany;
                import java.util.Set;
                @Entity
                public class Owner extends BaseEntity {
                    private String lastName;
                    @OneToMany
                    private Set<Pet> pets;
                    public String getLastName() { return lastName; }
                    public void setLastName(String lastName) { this.lastName = lastName; }
                    public Set<Pet> getPets() { return pets; }
                    public void setPets(Set<Pet> pets) { this.pets = pets; }
                }
                """);
        writeJava(srcProject, "com/petclinic/owner/OwnerRepository.java", """
                package com.petclinic.owner;
                import org.springframework.data.jpa.repository.JpaRepository;
                public interface OwnerRepository extends JpaRepository<Owner, Integer> {
                    Owner findByLastName(String lastName);
                }
                """);
        writeJava(srcProject, "com/petclinic/owner/PetTypeFormatter.java", """
                package com.petclinic.owner;
                import org.springframework.format.Formatter;
                import org.springframework.stereotype.Component;
                @Component
                public class PetTypeFormatter implements Formatter<PetType> {
                    @Override
                    public String print(PetType object) { return object.getName(); }
                    @Override
                    public PetType parse(String text) {
                        PetType pt = new PetType();
                        pt.setName(text);
                        return pt;
                    }
                }
                """);
        writeJava(srcProject, "com/petclinic/owner/OwnerController.java", """
                package com.petclinic.owner;
                import org.springframework.stereotype.Controller;
                import org.springframework.web.bind.annotation.GetMapping;
                import org.springframework.web.bind.annotation.InitBinder;
                import org.springframework.web.bind.annotation.ModelAttribute;
                @Controller
                public class OwnerController {
                    private final OwnerRepository owners;

                    public OwnerController(OwnerRepository owners) {
                        this.owners = owners;
                    }

                    @InitBinder
                    public void setAllowedFields() {}

                    @ModelAttribute("owner")
                    public Owner findOwner(Integer id) {
                        return id == null ? new Owner() : owners.findById(id);
                    }

                    @GetMapping("/owners")
                    public Owner processFindForm(String lastName) {
                        return owners.findByLastName(lastName);
                    }

                    @GetMapping("/owners/new")
                    public String initCreationForm() {
                        return "createOrUpdateOwnerForm";
                    }
                }
                """);
        // Unrelated Vet domain — should be completely dropped!
        writeJava(srcProject, "com/petclinic/vet/Vet.java", """
                package com.petclinic.vet;
                import com.petclinic.model.BaseEntity;
                import jakarta.persistence.Entity;
                @Entity
                public class Vet extends BaseEntity {
                    private String specialty;
                    public String getSpecialty() { return specialty; }
                }
                """);
        writeJava(srcProject, "com/petclinic/vet/VetRepository.java", """
                package com.petclinic.vet;
                import org.springframework.data.jpa.repository.JpaRepository;
                public interface VetRepository extends JpaRepository<Vet, Integer> {}
                """);
        writeJava(srcProject, "com/petclinic/vet/VetController.java", """
                package com.petclinic.vet;
                import org.springframework.stereotype.Controller;
                import org.springframework.web.bind.annotation.GetMapping;
                @Controller
                public class VetController {
                    private final VetRepository vets;
                    public VetController(VetRepository vets) { this.vets = vets; }
                    @GetMapping("/vets")
                    public Vet showVets(Integer id) { return vets.findById(id); }
                }
                """);

        SlicerConfig config = new SlicerConfig();
        config.getProject().setSource(srcProject.toString());
        config.getProject().setOutput(outProject.toString());
        config.setCutpoints(List.of("com.petclinic.owner.OwnerController#processFindForm(String)"));
        config.getVerification().setCompileOutput(true);
        config.getVerification().setGenerateReport(true);

        SlicePipeline pipeline = createJavacPipeline();
        SlicePipeline.SliceResult result = pipeline.execute(config, false);

        assertTrue(result.verification().success(), "Sliced PetClinic mini app must compile:\n" + result.verification().output());

        Set<String> kept = result.keepSet().keptProjectTypeFqns(result.graph());
        // Required Spring Boot + MVC + JPA closure
        assertTrue(kept.contains("com.petclinic.PetClinicApplication"));
        assertTrue(kept.contains("com.petclinic.owner.OwnerController"));
        assertTrue(kept.contains("com.petclinic.owner.OwnerRepository"));
        assertTrue(kept.contains("com.petclinic.owner.Owner"));
        assertTrue(kept.contains("com.petclinic.model.BaseEntity"));
        assertTrue(kept.contains("com.petclinic.owner.Pet"));
        assertTrue(kept.contains("com.petclinic.owner.PetType"));
        assertTrue(kept.contains("com.petclinic.owner.PetTypeFormatter"));

        // Unrelated Vet domain excluded!
        assertFalse(kept.contains("com.petclinic.vet.VetController"));
        assertFalse(kept.contains("com.petclinic.vet.VetRepository"));
        assertFalse(kept.contains("com.petclinic.vet.Vet"));

        // Controller MVC hooks retained, uncalled handler pruned!
        String prunedOwnerController = Files.readString(outProject.resolve("src/main/java/com/petclinic/owner/OwnerController.java"));
        assertTrue(prunedOwnerController.contains("processFindForm"));
        assertTrue(prunedOwnerController.contains("setAllowedFields"), "@InitBinder hook must be retained");
        assertTrue(prunedOwnerController.contains("findOwner"), "@ModelAttribute hook must be retained");
        assertFalse(prunedOwnerController.contains("initCreationForm"), "Uncalled controller handler should be pruned");
    }

    private SlicePipeline createJavacPipeline() {
        return new SlicePipeline(
                List.of(new InProcessJavacBuildAdapter()),
                new AsmBytecodeIndexer(),
                List.of(
                        new SpringCorePlugin(),
                        new SpringMvcPlugin(),
                        new SpringJpaPlugin(),
                        new SpringCommonExtrasPlugin()
                ),
                new OpenRewriteSourcePruner(),
                List.of(new CopyAllResourceStrategy())
        );
    }

    private static void writeJava(Path projectRoot, String relPath, String content) throws IOException {
        Path file = projectRoot.resolve("src/main/java").resolve(relPath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    /**
     * Lightweight test BuildToolAdapter using the in-process JDK compiler so tests are fast and offline.
     */
    private static final class InProcessJavacBuildAdapter implements BuildToolAdapter {
        @Override
        public SlicerConfig.BuildToolType toolType() {
            return SlicerConfig.BuildToolType.MAVEN;
        }

        @Override
        public boolean supports(Path projectRoot) {
            return Files.isDirectory(projectRoot.resolve("src/main/java"));
        }

        @Override
        public ProjectModel loadProject(Path projectRoot, SlicerConfig config) {
            VerificationResult res = compile(projectRoot, config);
            if (!res.success()) {
                throw new IllegalStateException("Fixture compile failed:\n" + res.output());
            }
            ProjectModel.ModuleModel mod = new ProjectModel.ModuleModel(
                    ".",
                    projectRoot.getFileName().toString(),
                    projectRoot,
                    null,
                    List.of(projectRoot.resolve("src/main/java")),
                    Files.isDirectory(projectRoot.resolve("src/main/resources"))
                            ? List.of(projectRoot.resolve("src/main/resources")) : List.of(),
                    projectRoot.resolve("target/classes"),
                    null,
                    List.of()
            );
            return new ProjectModel(projectRoot, SlicerConfig.BuildToolType.MAVEN, List.of(mod), List.of());
        }

        @Override
        public VerificationResult compile(Path projectRoot, SlicerConfig config) {
            JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
            assertNotNull(compiler, "JDK compiler must be available");
            Path srcDir = projectRoot.resolve("src/main/java");
            Path classesDir = projectRoot.resolve("target/classes");
            try {
                Files.createDirectories(classesDir);
                List<String> args = new ArrayList<>();
                args.add("-d");
                args.add(classesDir.toString());
                try (Stream<Path> walk = Files.walk(srcDir)) {
                    walk.filter(p -> p.toString().endsWith(".java"))
                            .forEach(p -> args.add(p.toString()));
                }
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                int exit = compiler.run(null, out, out, args.toArray(String[]::new));
                return new VerificationResult(exit == 0, "javac", exit, out.toString(StandardCharsets.UTF_8));
            } catch (IOException e) {
                return new VerificationResult(false, "javac", -1, e.getMessage());
            }
        }
    }
}
