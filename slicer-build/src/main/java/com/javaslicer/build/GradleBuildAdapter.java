package com.javaslicer.build;

import com.javaslicer.config.SlicerConfig;
import com.javaslicer.model.ArtifactNode;
import com.javaslicer.spi.BuildToolAdapter;
import com.javaslicer.spi.ProjectModel;
import com.javaslicer.spi.VerificationResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class GradleBuildAdapter implements BuildToolAdapter {
    private static final Logger log = LoggerFactory.getLogger(GradleBuildAdapter.class);

    private static final Pattern INCLUDE_PATTERN = Pattern.compile("include\\s*\\(?([^\\)\\r\\n]+)\\)?");
    private static final Pattern QUOTED_STRING = Pattern.compile("['\"]([^'\"]+)['\"]");
    private static final Pattern DEP_LINE_PATTERN = Pattern.compile(
            "\\b(implementation|api|compileOnly|runtimeOnly|annotationProcessor)\\s*\\(?\\s*['\"]([^:'\"]+):([^:'\"]+)(?::([^'\"]+))?['\"]");

    @Override
    public SlicerConfig.BuildToolType toolType() {
        return SlicerConfig.BuildToolType.GRADLE;
    }

    @Override
    public boolean supports(Path projectRoot) {
        return Files.isRegularFile(projectRoot.resolve("build.gradle"))
                || Files.isRegularFile(projectRoot.resolve("build.gradle.kts"))
                || Files.isRegularFile(projectRoot.resolve("settings.gradle"))
                || Files.isRegularFile(projectRoot.resolve("settings.gradle.kts"));
    }

    @Override
    public ProjectModel loadProject(Path projectRoot, SlicerConfig config) {
        Path normalizedRoot = projectRoot.toAbsolutePath().normalize();
        List<ProjectModel.ModuleModel> modules = discoverModules(normalizedRoot);

        boolean anyClassesExist = modules.stream()
                .anyMatch(m -> m.classesDir() != null && Files.isDirectory(m.classesDir()));
        if (config.getBuild().isCompileSourceIfNeeded() || !anyClassesExist) {
            VerificationResult compileRes = compile(normalizedRoot, config);
            if (!compileRes.success()) {
                throw new IllegalStateException("Failed to compile source Gradle project:\n" + compileRes.output());
            }
        }

        List<ArtifactNode> artifacts = resolveClasspathArtifacts(normalizedRoot, config);
        return new ProjectModel(normalizedRoot, SlicerConfig.BuildToolType.GRADLE, modules, artifacts);
    }

    @Override
    public VerificationResult compile(Path projectRoot, SlicerConfig config) {
        List<String> cmd = List.of(
                resolveGradleExecutable(projectRoot),
                "compileJava",
                "--no-daemon"
        );
        return ProcessRunner.run(projectRoot, cmd, config, 10);
    }

    private List<ProjectModel.ModuleModel> discoverModules(Path root) {
        List<ProjectModel.ModuleModel> modules = new ArrayList<>();
        Path rootBuild = findBuildFile(root);
        modules.add(buildModuleModel(root, root, ".", root.getFileName().toString(), rootBuild, null));

        Path settings = Files.isRegularFile(root.resolve("settings.gradle.kts"))
                ? root.resolve("settings.gradle.kts")
                : root.resolve("settings.gradle");
        if (Files.isRegularFile(settings)) {
            try {
                String text = Files.readString(settings, StandardCharsets.UTF_8);
                Matcher m = INCLUDE_PATTERN.matcher(text);
                while (m.find()) {
                    String args = m.group(1);
                    Matcher q = QUOTED_STRING.matcher(args);
                    while (q.find()) {
                        String sub = q.group(1).replaceFirst("^:", "").replace(':', '/');
                        Path subDir = root.resolve(sub).normalize();
                        if (Files.isDirectory(subDir)) {
                            Path subBuild = findBuildFile(subDir);
                            modules.add(buildModuleModel(root, subDir, sub, subDir.getFileName().toString(), subBuild, "."));
                        }
                    }
                }
            } catch (IOException e) {
                log.warn("Failed to parse {}: {}", settings, e.getMessage());
            }
        }
        return modules;
    }

    private ProjectModel.ModuleModel buildModuleModel(
            Path root,
            Path moduleDir,
            String moduleId,
            String name,
            Path buildFile,
            String parentModuleId
    ) {
        List<Path> srcDirs = new ArrayList<>();
        Path mainJava = moduleDir.resolve("src/main/java");
        if (Files.isDirectory(mainJava)) {
            srcDirs.add(mainJava);
        }
        List<Path> resDirs = new ArrayList<>();
        Path mainRes = moduleDir.resolve("src/main/resources");
        if (Files.isDirectory(mainRes)) {
            resDirs.add(mainRes);
        }
        Path classesDir = moduleDir.resolve("build/classes/java/main");
        List<ProjectModel.DeclaredDependency> deps = buildFile != null ? parseDeclaredDeps(buildFile) : List.of();
        return new ProjectModel.ModuleModel(moduleId, name, moduleDir, buildFile, srcDirs, resDirs, classesDir, parentModuleId, deps);
    }

    private List<ProjectModel.DeclaredDependency> parseDeclaredDeps(Path buildFile) {
        List<ProjectModel.DeclaredDependency> deps = new ArrayList<>();
        try {
            String content = Files.readString(buildFile, StandardCharsets.UTF_8);
            Matcher m = DEP_LINE_PATTERN.matcher(content);
            while (m.find()) {
                String conf = m.group(1);
                String group = m.group(2);
                String artifact = m.group(3);
                String version = m.group(4) == null ? "" : m.group(4);
                String scope = "runtimeOnly".equals(conf) ? "runtime" : "compile";
                deps.add(new ProjectModel.DeclaredDependency(group, artifact, version, scope, false));
            }
        } catch (IOException e) {
            log.warn("Failed to read {}: {}", buildFile, e.getMessage());
        }
        return deps;
    }

    private List<ArtifactNode> resolveClasspathArtifacts(Path projectRoot, SlicerConfig config) {
        Map<String, ArtifactNode> artifacts = new LinkedHashMap<>();
        Path initScript = null;
        try {
            initScript = Files.createTempFile("java-slicer-gradle-init-", ".gradle");
            String script = """
                    allprojects {
                        tasks.register("javaSlicerDumpClasspath") {
                            doLast {
                                ["compileClasspath", "runtimeClasspath"].each { confName ->
                                    def conf = project.configurations.findByName(confName)
                                    if (conf != null && conf.canBeResolved) {
                                        conf.resolvedConfiguration.resolvedArtifacts.each { art ->
                                            def id = art.moduleVersion.id
                                            println "SLICER_ARTIFACT|" + id.group + "|" + id.name + "|" + id.version + "|" + confName + "|" + art.file.absolutePath
                                        }
                                    }
                                }
                            }
                        }
                    }
                    """;
            Files.writeString(initScript, script, StandardCharsets.UTF_8);

            List<String> cmd = List.of(
                    resolveGradleExecutable(projectRoot),
                    "--init-script", initScript.toAbsolutePath().toString(),
                    "javaSlicerDumpClasspath",
                    "--no-daemon",
                    "-q"
            );
            VerificationResult res = ProcessRunner.run(projectRoot, cmd, config, 5);
            if (!res.success()) {
                log.warn("Gradle classpath dump failed (exit {}); continuing without full JAR index.", res.exitCode());
                return List.of();
            }
            for (String line : res.output().split("\\R")) {
                if (line.startsWith("SLICER_ARTIFACT|")) {
                    String[] parts = line.split("\\|", 6);
                    if (parts.length == 6) {
                        String scope = "runtimeClasspath".equals(parts[4]) ? "runtime" : "compile";
                        ArtifactNode node = new ArtifactNode(parts[1], parts[2], parts[3], scope, Path.of(parts[5]));
                        artifacts.putIfAbsent(node.groupAndArtifact(), node);
                    }
                }
            }
        } catch (IOException e) {
            log.warn("Failed to extract Gradle classpath artifacts: {}", e.getMessage());
        } finally {
            if (initScript != null) {
                try {
                    Files.deleteIfExists(initScript);
                } catch (IOException ignored) {
                }
            }
        }
        return new ArrayList<>(artifacts.values());
    }

    private Path findBuildFile(Path dir) {
        if (Files.isRegularFile(dir.resolve("build.gradle.kts"))) {
            return dir.resolve("build.gradle.kts");
        }
        if (Files.isRegularFile(dir.resolve("build.gradle"))) {
            return dir.resolve("build.gradle");
        }
        return null;
    }

    private String resolveGradleExecutable(Path projectRoot) {
        boolean isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");
        Path wrapper = projectRoot.resolve(isWindows ? "gradlew.bat" : "gradlew");
        if (Files.isRegularFile(wrapper)) {
            if (!isWindows && !Files.isExecutable(wrapper)) {
                wrapper.toFile().setExecutable(true);
            }
            return wrapper.toAbsolutePath().toString();
        }
        return isWindows ? "gradle.bat" : "gradle";
    }
}
