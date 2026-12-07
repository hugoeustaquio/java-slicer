package com.javaslicer.build;

import com.javaslicer.config.SlicerConfig;
import com.javaslicer.model.ArtifactNode;
import com.javaslicer.spi.BuildToolAdapter;
import com.javaslicer.spi.ProjectModel;
import com.javaslicer.spi.VerificationResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

public final class MavenBuildAdapter implements BuildToolAdapter {
    private static final Logger log = LoggerFactory.getLogger(MavenBuildAdapter.class);

    @Override
    public SlicerConfig.BuildToolType toolType() {
        return SlicerConfig.BuildToolType.MAVEN;
    }

    @Override
    public boolean supports(Path projectRoot) {
        return Files.isRegularFile(projectRoot.resolve("pom.xml"));
    }

    @Override
    public ProjectModel loadProject(Path projectRoot, SlicerConfig config) {
        Path normalizedRoot = projectRoot.toAbsolutePath().normalize();
        List<ProjectModel.ModuleModel> modules = new ArrayList<>();
        Set<String> moduleArtifactIds = new HashSet<>();

        discoverModules(normalizedRoot, normalizedRoot, null, modules, moduleArtifactIds);

        // Compile source project if needed so compiled .class files exist for ASM indexing
        boolean anyClassesExist = modules.stream()
                .anyMatch(m -> m.classesDir() != null && Files.isDirectory(m.classesDir()));
        if (config.getBuild().isCompileSourceIfNeeded() || !anyClassesExist) {
            VerificationResult compileRes = compile(normalizedRoot, config);
            if (!compileRes.success()) {
                throw new IllegalStateException("Failed to compile source Maven project:\n" + compileRes.output());
            }
        }

        // Resolve external classpath JARs via dependency:build-classpath
        List<ArtifactNode> artifacts = resolveClasspathArtifacts(normalizedRoot, config);
        return new ProjectModel(normalizedRoot, SlicerConfig.BuildToolType.MAVEN, modules, artifacts);
    }

    @Override
    public VerificationResult compile(Path projectRoot, SlicerConfig config) {
        List<String> cmd = new ArrayList<>();
        cmd.add(resolveMavenExecutable(projectRoot));
        cmd.add("-B");
        cmd.add("-DskipTests");
        cmd.add("compile");
        return ProcessRunner.run(projectRoot, cmd, config, 10);
    }

    private void discoverModules(
            Path workspaceRoot,
            Path moduleDir,
            String parentModuleId,
            List<ProjectModel.ModuleModel> out,
            Set<String> moduleArtifactIds
    ) {
        Path pom = moduleDir.resolve("pom.xml");
        if (!Files.isRegularFile(pom)) {
            return;
        }
        String rel = workspaceRoot.relativize(moduleDir).toString().replace('\\', '/');
        String moduleId = rel.isEmpty() ? "." : rel;

        ParsedPom parsed = parsePom(pom);
        String name = parsed.artifactId != null ? parsed.artifactId : moduleDir.getFileName().toString();
        moduleArtifactIds.add(name);

        List<Path> sourceDirs = new ArrayList<>();
        Path defaultSrc = moduleDir.resolve(parsed.sourceDirectory != null ? parsed.sourceDirectory : "src/main/java");
        if (Files.isDirectory(defaultSrc)) {
            sourceDirs.add(defaultSrc);
        }
        // Also check generated sources (e.g. MapStruct / QueryDSL / OpenAPI)
        Path generatedSrc = moduleDir.resolve("target/generated-sources/annotations");
        if (Files.isDirectory(generatedSrc)) {
            sourceDirs.add(generatedSrc);
        }

        List<Path> resourceDirs = new ArrayList<>();
        Path defaultRes = moduleDir.resolve("src/main/resources");
        if (Files.isDirectory(defaultRes)) {
            resourceDirs.add(defaultRes);
        }

        Path classesDir = moduleDir.resolve("target/classes");

        out.add(new ProjectModel.ModuleModel(
                moduleId,
                name,
                moduleDir,
                pom,
                sourceDirs,
                resourceDirs,
                classesDir,
                parentModuleId,
                parsed.dependencies
        ));

        for (String sub : parsed.modules) {
            Path subDir = moduleDir.resolve(sub).normalize();
            discoverModules(workspaceRoot, subDir, moduleId, out, moduleArtifactIds);
        }
    }

    private List<ArtifactNode> resolveClasspathArtifacts(Path projectRoot, SlicerConfig config) {
        Map<String, ArtifactNode> artifactsByCoord = new LinkedHashMap<>();
        Path tmpFile = null;
        try {
            tmpFile = Files.createTempFile("java-slicer-mvn-cp-", ".txt");
            List<String> cmd = List.of(
                    resolveMavenExecutable(projectRoot),
                    "-B",
                    "-q",
                    "dependency:build-classpath",
                    "-Dmdep.outputFile=" + tmpFile.toAbsolutePath(),
                    "-Dmdep.appendOutput=true",
                    "-DincludeScope=runtime"
            );
            VerificationResult res = ProcessRunner.run(projectRoot, cmd, config, 5);
            if (!res.success()) {
                log.warn("Maven dependency:build-classpath returned exit {}; continuing without full JAR index.", res.exitCode());
                return List.of();
            }
            String content = Files.readString(tmpFile, StandardCharsets.UTF_8);
            for (String line : content.split("\\R")) {
                for (String entry : line.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
                    String trimmed = entry.trim();
                    if (trimmed.isEmpty() || !trimmed.endsWith(".jar")) {
                        continue;
                    }
                    Path jarPath = Path.of(trimmed);
                    ArtifactNode node = inferArtifactFromJarPath(jarPath);
                    artifactsByCoord.putIfAbsent(node.groupAndArtifact(), node);
                }
            }
        } catch (IOException e) {
            log.warn("Failed to resolve Maven classpath artifacts: {}", e.getMessage());
        } finally {
            if (tmpFile != null) {
                try {
                    Files.deleteIfExists(tmpFile);
                } catch (IOException ignored) {
                }
            }
        }
        return new ArrayList<>(artifactsByCoord.values());
    }

    static ArtifactNode inferArtifactFromJarPath(Path jarPath) {
        // Standard Maven layout: .../.m2/repository/<groupPath>/<artifactId>/<version>/<artifactId>-<version>.jar
        String normalized = jarPath.toAbsolutePath().toString().replace('\\', '/');
        int repoIdx = normalized.indexOf("/repository/");
        if (repoIdx >= 0) {
            String inside = normalized.substring(repoIdx + "/repository/".length());
            String[] parts = inside.split("/");
            if (parts.length >= 4) {
                String version = parts[parts.length - 2];
                String artifactId = parts[parts.length - 3];
                StringBuilder group = new StringBuilder();
                for (int i = 0; i < parts.length - 3; i++) {
                    if (i > 0) group.append('.');
                    group.append(parts[i]);
                }
                return new ArtifactNode(group.toString(), artifactId, version, "compile", jarPath);
            }
        }
        String fileName = jarPath.getFileName().toString();
        String base = fileName.endsWith(".jar") ? fileName.substring(0, fileName.length() - 4) : fileName;
        return new ArtifactNode("unknown", base, "", "compile", jarPath);
    }

    private String resolveMavenExecutable(Path projectRoot) {
        boolean isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");
        Path wrapper = projectRoot.resolve(isWindows ? "mvnw.cmd" : "mvnw");
        if (Files.isRegularFile(wrapper)) {
            if (!isWindows && !Files.isExecutable(wrapper)) {
                wrapper.toFile().setExecutable(true);
            }
            return wrapper.toAbsolutePath().toString();
        }
        return isWindows ? "mvn.cmd" : "mvn";
    }

    private ParsedPom parsePom(Path pomPath) {
        ParsedPom result = new ParsedPom();
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(false);
            Document doc = factory.newDocumentBuilder().parse(pomPath.toFile());
            Element root = doc.getDocumentElement();

            result.artifactId = directChildText(root, "artifactId");

            Element buildEl = directChildElement(root, "build");
            if (buildEl != null) {
                result.sourceDirectory = directChildText(buildEl, "sourceDirectory");
            }

            Element modulesEl = directChildElement(root, "modules");
            if (modulesEl != null) {
                NodeList children = modulesEl.getChildNodes();
                for (int i = 0; i < children.getLength(); i++) {
                    Node n = children.item(i);
                    if (n instanceof Element el && "module".equals(el.getTagName())) {
                        String text = el.getTextContent().trim();
                        if (!text.isEmpty()) {
                            result.modules.add(text);
                        }
                    }
                }
            }

            Element depsEl = directChildElement(root, "dependencies");
            if (depsEl != null) {
                NodeList children = depsEl.getChildNodes();
                for (int i = 0; i < children.getLength(); i++) {
                    Node n = children.item(i);
                    if (n instanceof Element dep && "dependency".equals(dep.getTagName())) {
                        String g = directChildText(dep, "groupId");
                        String a = directChildText(dep, "artifactId");
                        String v = directChildText(dep, "version");
                        String scope = directChildText(dep, "scope");
                        if (g != null && a != null) {
                            result.dependencies.add(new ProjectModel.DeclaredDependency(
                                    g, a, v == null ? "" : v, scope == null ? "compile" : scope, false));
                        }
                    }
                }
            }
        } catch (Exception e) {
            log.warn("Failed to parse {}: {}", pomPath, e.getMessage());
        }
        return result;
    }

    private static Element directChildElement(Element parent, String tag) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node n = children.item(i);
            if (n instanceof Element el && tag.equals(el.getTagName())) {
                return el;
            }
        }
        return null;
    }

    private static String directChildText(Element parent, String tag) {
        Element el = directChildElement(parent, tag);
        return el == null ? null : el.getTextContent().trim();
    }

    private static final class ParsedPom {
        String artifactId;
        String sourceDirectory;
        final List<String> modules = new ArrayList<>();
        final List<ProjectModel.DeclaredDependency> dependencies = new ArrayList<>();
    }
}
