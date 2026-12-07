package com.javaslicer.config;

import java.util.ArrayList;
import java.util.List;

public class SlicerConfig {
    private int version = 1;
    private ProjectConfig project = new ProjectConfig();
    private String cutpoint;
    private List<String> cutpoints = new ArrayList<>();
    private SlicingConfig slicing = new SlicingConfig();
    private BuildConfig build = new BuildConfig();
    private ResourcesConfig resources = new ResourcesConfig();
    private FrameworksConfig frameworks = new FrameworksConfig();
    private VerificationConfig verification = new VerificationConfig();

    public List<String> resolvedCutpoints() {
        List<String> all = new ArrayList<>();
        if (cutpoint != null && !cutpoint.isBlank()) {
            all.add(cutpoint.trim());
        }
        if (cutpoints != null) {
            for (String cp : cutpoints) {
                if (cp != null && !cp.isBlank()) {
                    all.add(cp.trim());
                }
            }
        }
        return all;
    }

    public int getVersion() { return version; }
    public void setVersion(int version) { this.version = version; }

    public ProjectConfig getProject() { return project; }
    public void setProject(ProjectConfig project) { this.project = project; }

    public String getCutpoint() { return cutpoint; }
    public void setCutpoint(String cutpoint) { this.cutpoint = cutpoint; }

    public List<String> getCutpoints() { return cutpoints; }
    public void setCutpoints(List<String> cutpoints) { this.cutpoints = cutpoints; }

    public SlicingConfig getSlicing() { return slicing; }
    public void setSlicing(SlicingConfig slicing) { this.slicing = slicing; }

    public BuildConfig getBuild() { return build; }
    public void setBuild(BuildConfig build) { this.build = build; }

    public ResourcesConfig getResources() { return resources; }
    public void setResources(ResourcesConfig resources) { this.resources = resources; }

    public FrameworksConfig getFrameworks() { return frameworks; }
    public void setFrameworks(FrameworksConfig frameworks) { this.frameworks = frameworks; }

    public VerificationConfig getVerification() { return verification; }
    public void setVerification(VerificationConfig verification) { this.verification = verification; }

    public enum BuildToolType {
        AUTO, MAVEN, GRADLE
    }

    public enum Granularity {
        METHOD, CLASS
    }

    public enum AmbiguityPolicy {
        ALL, FILTER_BY_PROFILE, FAIL
    }

    public enum ResourceStrategyType {
        COPY_ALL, SELECTIVE
    }

    public static class ProjectConfig {
        private String source;
        private String output;
        private String buildTool = "auto";
        private String javaHome;

        public BuildToolType resolvedBuildTool() {
            if (buildTool == null) return BuildToolType.AUTO;
            return switch (buildTool.trim().toLowerCase()) {
                case "maven", "mvn" -> BuildToolType.MAVEN;
                case "gradle" -> BuildToolType.GRADLE;
                default -> BuildToolType.AUTO;
            };
        }

        public String getSource() { return source; }
        public void setSource(String source) { this.source = source; }

        public String getOutput() { return output; }
        public void setOutput(String output) { this.output = output; }

        public String getBuildTool() { return buildTool; }
        public void setBuildTool(String buildTool) { this.buildTool = buildTool; }

        public String getJavaHome() { return javaHome; }
        public void setJavaHome(String javaHome) { this.javaHome = javaHome; }
    }

    public static class SlicingConfig {
        private String granularity = "method";
        private boolean pruneUnusedFields = true;
        private boolean pruneConstructorParams = true;
        private boolean preserveModuleStructure = true;
        private String ambiguousImplementations = "all";
        private boolean includeTests = false;

        public Granularity resolvedGranularity() {
            if ("class".equalsIgnoreCase(granularity)) {
                return Granularity.CLASS;
            }
            return Granularity.METHOD;
        }

        public AmbiguityPolicy resolvedAmbiguityPolicy() {
            if (ambiguousImplementations == null) return AmbiguityPolicy.ALL;
            return switch (ambiguousImplementations.trim().toLowerCase()) {
                case "fail" -> AmbiguityPolicy.FAIL;
                case "filter-by-profile", "filter_by_profile" -> AmbiguityPolicy.FILTER_BY_PROFILE;
                default -> AmbiguityPolicy.ALL;
            };
        }

        public String getGranularity() { return granularity; }
        public void setGranularity(String granularity) { this.granularity = granularity; }

        public boolean isPruneUnusedFields() { return pruneUnusedFields; }
        public void setPruneUnusedFields(boolean pruneUnusedFields) { this.pruneUnusedFields = pruneUnusedFields; }

        public boolean isPruneConstructorParams() { return pruneConstructorParams; }
        public void setPruneConstructorParams(boolean pruneConstructorParams) { this.pruneConstructorParams = pruneConstructorParams; }

        public boolean isPreserveModuleStructure() { return preserveModuleStructure; }
        public void setPreserveModuleStructure(boolean preserveModuleStructure) { this.preserveModuleStructure = preserveModuleStructure; }

        public String getAmbiguousImplementations() { return ambiguousImplementations; }
        public void setAmbiguousImplementations(String ambiguousImplementations) { this.ambiguousImplementations = ambiguousImplementations; }

        public boolean isIncludeTests() { return includeTests; }
        public void setIncludeTests(boolean includeTests) { this.includeTests = includeTests; }
    }

    public static class BuildConfig {
        private boolean compileSourceIfNeeded = true;
        private boolean pruneDependencies = true;
        private boolean keepRuntimeScopeDeps = true;
        private List<String> keepDependencies = new ArrayList<>();

        public boolean isCompileSourceIfNeeded() { return compileSourceIfNeeded; }
        public void setCompileSourceIfNeeded(boolean compileSourceIfNeeded) { this.compileSourceIfNeeded = compileSourceIfNeeded; }

        public boolean isPruneDependencies() { return pruneDependencies; }
        public void setPruneDependencies(boolean pruneDependencies) { this.pruneDependencies = pruneDependencies; }

        public boolean isKeepRuntimeScopeDeps() { return keepRuntimeScopeDeps; }
        public void setKeepRuntimeScopeDeps(boolean keepRuntimeScopeDeps) { this.keepRuntimeScopeDeps = keepRuntimeScopeDeps; }

        public List<String> getKeepDependencies() { return keepDependencies; }
        public void setKeepDependencies(List<String> keepDependencies) { this.keepDependencies = keepDependencies; }
    }

    public static class ResourcesConfig {
        private String strategy = "copy_all";
        private List<String> excludePatterns = new ArrayList<>();

        public ResourceStrategyType resolvedStrategy() {
            if ("selective".equalsIgnoreCase(strategy)) {
                return ResourceStrategyType.SELECTIVE;
            }
            return ResourceStrategyType.COPY_ALL;
        }

        public String getStrategy() { return strategy; }
        public void setStrategy(String strategy) { this.strategy = strategy; }

        public List<String> getExcludePatterns() { return excludePatterns; }
        public void setExcludePatterns(List<String> excludePatterns) { this.excludePatterns = excludePatterns; }
    }

    public static class FrameworksConfig {
        private SpringFrameworkConfig spring = new SpringFrameworkConfig();
        private JpaFrameworkConfig jpa = new JpaFrameworkConfig();
        private MyBatisFrameworkConfig mybatis = new MyBatisFrameworkConfig();
        private JacksonFrameworkConfig jackson = new JacksonFrameworkConfig();

        public SpringFrameworkConfig getSpring() { return spring; }
        public void setSpring(SpringFrameworkConfig spring) { this.spring = spring; }

        public JpaFrameworkConfig getJpa() { return jpa; }
        public void setJpa(JpaFrameworkConfig jpa) { this.jpa = jpa; }

        public MyBatisFrameworkConfig getMybatis() { return mybatis; }
        public void setMybatis(MyBatisFrameworkConfig mybatis) { this.mybatis = mybatis; }

        public JacksonFrameworkConfig getJackson() { return jackson; }
        public void setJackson(JacksonFrameworkConfig jackson) { this.jackson = jackson; }
    }

    public static class SpringFrameworkConfig {
        private boolean enabled = true;
        private List<String> profiles = new ArrayList<>(List.of("default"));
        private boolean keepEntrypoint = true;
        private boolean keepGlobalWebComponents = true;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public List<String> getProfiles() { return profiles; }
        public void setProfiles(List<String> profiles) { this.profiles = profiles; }

        public boolean isKeepEntrypoint() { return keepEntrypoint; }
        public void setKeepEntrypoint(boolean keepEntrypoint) { this.keepEntrypoint = keepEntrypoint; }

        public boolean isKeepGlobalWebComponents() { return keepGlobalWebComponents; }
        public void setKeepGlobalWebComponents(boolean keepGlobalWebComponents) { this.keepGlobalWebComponents = keepGlobalWebComponents; }
    }

    public static class JpaFrameworkConfig {
        private boolean enabled = true;
        private boolean followEntityRelations = true;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public boolean isFollowEntityRelations() { return followEntityRelations; }
        public void setFollowEntityRelations(boolean followEntityRelations) { this.followEntityRelations = followEntityRelations; }
    }

    public static class MyBatisFrameworkConfig {
        private boolean enabled = false;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
    }

    public static class JacksonFrameworkConfig {
        private boolean enabled = false;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
    }

    public static class VerificationConfig {
        private boolean compileOutput = true;
        private boolean generateReport = true;

        public boolean isCompileOutput() { return compileOutput; }
        public void setCompileOutput(boolean compileOutput) { this.compileOutput = compileOutput; }

        public boolean isGenerateReport() { return generateReport; }
        public void setGenerateReport(boolean generateReport) { this.generateReport = generateReport; }
    }
}
