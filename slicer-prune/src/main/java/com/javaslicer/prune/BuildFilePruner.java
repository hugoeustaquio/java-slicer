package com.javaslicer.prune;

import com.javaslicer.config.SlicerConfig;
import com.javaslicer.model.*;
import com.javaslicer.spi.ProjectModel;
import org.openrewrite.ExecutionContext;
import org.openrewrite.InMemoryExecutionContext;
import org.openrewrite.SourceFile;
import org.openrewrite.xml.XmlIsoVisitor;
import org.openrewrite.xml.XmlParser;
import org.openrewrite.xml.tree.Xml;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Prunes Maven {@code pom.xml} and Gradle {@code settings.gradle} / {@code build.gradle} files
 * using OpenRewrite XML LST (for Maven) and structured line pruning (for Gradle).
 */
public final class BuildFilePruner {
    private static final Logger log = LoggerFactory.getLogger(BuildFilePruner.class);
    private static final Pattern GRADLE_INCLUDE_LINE = Pattern.compile("^\\s*include\\s*\\(?\\s*['\"]([^'\"]+)['\"]\\s*\\)?\\s*$");

    public void emitBuildFiles(
            ProjectModel project,
            ProgramGraph graph,
            KeepSet keepSet,
            SlicerConfig config,
            Path outputDir,
            Set<String> keptModuleIds
    ) throws IOException {
        copyBuildWrappers(project.rootDir(), outputDir);

        Set<String> neededArtifacts = computeNeededArtifacts(graph, keepSet, config);

        if (project.buildTool() == SlicerConfig.BuildToolType.MAVEN) {
            for (ProjectModel.ModuleModel module : project.modules()) {
                if (!keptModuleIds.contains(module.moduleId())) {
                    continue;
                }
                if (module.buildFile() != null && Files.isRegularFile(module.buildFile())) {
                    Path targetPom = outputDir.resolve(project.rootDir().relativize(module.buildFile()));
                    Files.createDirectories(targetPom.getParent());
                    String rawPom = Files.readString(module.buildFile(), StandardCharsets.UTF_8);
                    String prunedPom = pruneMavenPom(rawPom, module, project, keptModuleIds, neededArtifacts, config);
                    Files.writeString(targetPom, prunedPom, StandardCharsets.UTF_8);
                }
            }
        } else if (project.buildTool() == SlicerConfig.BuildToolType.GRADLE) {
            emitGradleFiles(project, keptModuleIds, outputDir);
        }
    }

    private String pruneMavenPom(
            String rawPom,
            ProjectModel.ModuleModel module,
            ProjectModel project,
            Set<String> keptModuleIds,
            Set<String> neededArtifacts,
            SlicerConfig config
    ) {
        ExecutionContext ctx = new InMemoryExecutionContext(t -> log.debug("XML parse note: {}", t.getMessage()));
        List<SourceFile> parsed = XmlParser.builder().build().parse(ctx, rawPom).toList();
        if (parsed.isEmpty() || !(parsed.get(0) instanceof Xml.Document doc)) {
            return rawPom;
        }

        // Only prune external dependencies if we actually resolved classpath JARs (otherwise unsafe)
        boolean canPruneExternalDeps = config.getBuild().isPruneDependencies()
                && !project.resolvedArtifacts().isEmpty();

        Set<String> keptModuleNames = new HashSet<>();
        for (ProjectModel.ModuleModel m : project.modules()) {
            if (keptModuleIds.contains(m.moduleId())) {
                keptModuleNames.add(m.name());
            }
        }
        Set<String> allModuleNames = new HashSet<>();
        for (ProjectModel.ModuleModel m : project.modules()) {
            allModuleNames.add(m.name());
        }

        Xml.Document updated = (Xml.Document) new XmlIsoVisitor<ExecutionContext>() {
            @Override
            public Xml.Tag visitTag(Xml.Tag tag, ExecutionContext executionContext) {
                // Prune excluded child <module> entries in aggregator POMs
                if ("module".equals(tag.getName()) && isParentTag(getCursor(), "modules")) {
                    String modRel = tag.getValue().orElse("").trim();
                    Path resolvedChild = module.rootDir().resolve(modRel).normalize();
                    String childId = project.rootDir().relativize(resolvedChild).toString().replace('\\', '/');
                    if (childId.isEmpty()) childId = ".";
                    if (!keptModuleIds.contains(childId)) {
                        return null;
                    }
                }

                // Prune <dependency> entries ONLY inside top-level <project><dependencies>
                // (never inside <dependencyManagement> or <build><plugins><plugin><dependencies>)
                if ("dependency".equals(tag.getName()) && isDirectProjectDependency(getCursor())) {
                    String groupId = childTagValue(tag, "groupId");
                    String artifactId = childTagValue(tag, "artifactId");
                    String scope = childTagValue(tag, "scope");
                    if (groupId != null && artifactId != null) {
                        // Drop sibling project module dependency if that sibling module was pruned
                        if (allModuleNames.contains(artifactId) && !keptModuleNames.contains(artifactId)) {
                            return null;
                        }
                        if (canPruneExternalDeps && shouldPruneExternalDependency(groupId, artifactId, scope, neededArtifacts, config)) {
                            return null;
                        }
                    }
                }

                return super.visitTag(tag, executionContext);
            }
        }.visit(doc, ctx);

        return updated != null ? updated.printAll() : rawPom;
    }

    private boolean shouldPruneExternalDependency(
            String groupId,
            String artifactId,
            String scope,
            Set<String> neededArtifacts,
            SlicerConfig config
    ) {
        String ga = groupId + ":" + artifactId;

        // Protect user allowlist
        for (String pinned : config.getBuild().getKeepDependencies()) {
            if (pinned.equals(ga) || (pinned.endsWith(":*") && ga.startsWith(pinned.substring(0, pinned.length() - 1)))) {
                return false;
            }
        }

        // Protect runtime/provided/test scopes when configured
        if (config.getBuild().isKeepRuntimeScopeDeps()) {
            if ("runtime".equalsIgnoreCase(scope) || "provided".equalsIgnoreCase(scope) || "test".equalsIgnoreCase(scope)) {
                return false;
            }
        }

        // Protect Spring Boot starters & autoconfigure/BOM meta-artifacts conservatively
        if (artifactId.startsWith("spring-boot-starter")
                || artifactId.contains("autoconfigure")
                || artifactId.contains("devtools")) {
            return false;
        }

        // Keep if any class from this exact artifact (or matching artifact prefix) is needed
        if (neededArtifacts.contains(ga)) {
            return false;
        }
        return true;
    }

    private Set<String> computeNeededArtifacts(ProgramGraph graph, KeepSet keepSet, SlicerConfig config) {
        Set<String> needed = new HashSet<>(keepSet.getClaimedRuntimeDependencies());
        needed.addAll(config.getBuild().getKeepDependencies());
        for (NodeId id : keepSet.allNodes()) {
            if (id.kind() == NodeKind.ARTIFACT) {
                needed.add(id.key());
            } else if (id.kind() == NodeKind.TYPE) {
                graph.findArtifactForType(id.key())
                        .ifPresent(a -> needed.add(a.groupAndArtifact()));
            }
        }
        return needed;
    }

    private void emitGradleFiles(ProjectModel project, Set<String> keptModuleIds, Path outputDir) throws IOException {
        // Copy settings.gradle / settings.gradle.kts (pruning excluded modules) and gradle.properties
        for (String name : List.of("settings.gradle", "settings.gradle.kts")) {
            Path settings = project.rootDir().resolve(name);
            if (Files.isRegularFile(settings)) {
                String content = Files.readString(settings, StandardCharsets.UTF_8);
                String pruned = pruneGradleSettings(content, keptModuleIds);
                Files.writeString(outputDir.resolve(name), pruned, StandardCharsets.UTF_8);
            }
        }
        Path props = project.rootDir().resolve("gradle.properties");
        if (Files.isRegularFile(props)) {
            Files.copy(props, outputDir.resolve("gradle.properties"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }

        for (ProjectModel.ModuleModel module : project.modules()) {
            if (!keptModuleIds.contains(module.moduleId())) {
                continue;
            }
            if (module.buildFile() != null && Files.isRegularFile(module.buildFile())) {
                Path target = outputDir.resolve(project.rootDir().relativize(module.buildFile()));
                Files.createDirectories(target.getParent());
                Files.copy(module.buildFile(), target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private String pruneGradleSettings(String content, Set<String> keptModuleIds) {
        StringBuilder sb = new StringBuilder();
        for (String line : content.split("\\R", -1)) {
            Matcher m = GRADLE_INCLUDE_LINE.matcher(line);
            if (m.matches()) {
                String sub = m.group(1).replaceFirst("^:", "").replace(':', '/');
                if (!keptModuleIds.contains(sub)) {
                    continue;
                }
            }
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    private void copyBuildWrappers(Path sourceRoot, Path outputDir) throws IOException {
        for (String file : List.of("mvnw", "mvnw.cmd", "gradlew", "gradlew.bat")) {
            Path src = sourceRoot.resolve(file);
            if (Files.isRegularFile(src)) {
                Path dst = outputDir.resolve(file);
                Files.createDirectories(dst.getParent());
                Files.copy(src, dst, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                if (Files.isExecutable(src)) {
                    dst.toFile().setExecutable(true);
                }
            }
        }
        for (String dir : List.of(".mvn", "gradle", "config")) {
            Path srcDir = sourceRoot.resolve(dir);
            if (Files.isDirectory(srcDir)) {
                copyDirectory(srcDir, outputDir.resolve(dir));
            }
        }
        // Copy auxiliary build config dirs under src/ (e.g. src/checkstyle, src/pmd, src/spotbugs)
        Path srcRoot = sourceRoot.resolve("src");
        if (Files.isDirectory(srcRoot)) {
            try (var children = Files.list(srcRoot)) {
                for (Path child : children.toList()) {
                    String name = child.getFileName().toString();
                    if (Files.isDirectory(child) && !"main".equals(name) && !"test".equals(name)) {
                        copyDirectory(child, outputDir.resolve("src").resolve(name));
                    }
                }
            }
        }
    }

    private static void copyDirectory(Path source, Path target) throws IOException {
        try (var stream = Files.walk(source)) {
            for (Path src : stream.toList()) {
                Path rel = source.relativize(src);
                Path dst = target.resolve(rel);
                if (Files.isDirectory(src)) {
                    Files.createDirectories(dst);
                } else {
                    Files.createDirectories(dst.getParent());
                    Files.copy(src, dst, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static boolean isParentTag(org.openrewrite.Cursor cursor, String name) {
        Object parent = cursor.getParentTreeCursor().getValue();
        return parent instanceof Xml.Tag t && name.equals(t.getName());
    }

    private static boolean isDirectProjectDependency(org.openrewrite.Cursor cursor) {
        org.openrewrite.Cursor parent = cursor.getParentTreeCursor();
        if (!(parent.getValue() instanceof Xml.Tag depsTag) || !"dependencies".equals(depsTag.getName())) {
            return false;
        }
        org.openrewrite.Cursor grandParent = parent.getParentTreeCursor();
        return grandParent.getValue() instanceof Xml.Tag projTag && "project".equals(projTag.getName());
    }

    private static String childTagValue(Xml.Tag parent, String childName) {
        return parent.getChild(childName)
                .flatMap(Xml.Tag::getValue)
                .map(String::trim)
                .orElse(null);
    }
}
