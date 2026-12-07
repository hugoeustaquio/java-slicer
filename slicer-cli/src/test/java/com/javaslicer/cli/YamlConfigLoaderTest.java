package com.javaslicer.cli;

import com.javaslicer.config.SlicerConfig;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class YamlConfigLoaderTest {

    @Test
    void loadsFullMultiCutpointYamlSchema() throws Exception {
        String yaml = """
                version: 1
                project:
                  source: ./samples/petclinic
                  output: ./out/petclinic-slice
                  buildTool: maven
                cutpoints:
                  - org.springframework.samples.petclinic.owner.OwnerController#processFindForm(int, Owner, BindingResult, Model)
                  - org.springframework.samples.petclinic.owner.OwnerController#showOwner(int)
                slicing:
                  granularity: method
                  pruneUnusedFields: true
                  pruneConstructorParams: true
                  preserveModuleStructure: true
                  ambiguousImplementations: filter-by-profile
                resources:
                  strategy: copy_all
                  excludePatterns:
                    - "static/images/**"
                frameworks:
                  spring:
                    enabled: true
                    profiles: [default, h2]
                    keepEntrypoint: true
                    keepGlobalWebComponents: true
                  jpa:
                    enabled: true
                    followEntityRelations: true
                  mybatis:
                    enabled: false
                verification:
                  compileOutput: true
                  generateReport: true
                """;

        SlicerConfig cfg = new YamlConfigLoader().loadFromString(yaml);
        assertEquals(1, cfg.getVersion());
        assertEquals("./samples/petclinic", cfg.getProject().getSource());
        assertEquals(SlicerConfig.BuildToolType.MAVEN, cfg.getProject().resolvedBuildTool());
        assertEquals(2, cfg.resolvedCutpoints().size());
        assertEquals(SlicerConfig.Granularity.METHOD, cfg.getSlicing().resolvedGranularity());
        assertEquals(SlicerConfig.AmbiguityPolicy.FILTER_BY_PROFILE, cfg.getSlicing().resolvedAmbiguityPolicy());
        assertEquals(SlicerConfig.ResourceStrategyType.COPY_ALL, cfg.getResources().resolvedStrategy());
        assertTrue(cfg.getFrameworks().getSpring().isEnabled());
        assertEquals(2, cfg.getFrameworks().getSpring().getProfiles().size());
        assertTrue(cfg.getFrameworks().getJpa().isFollowEntityRelations());
    }

    @Test
    void supportsSingleCutpointShorthandAndEnvInterpolation() throws Exception {
        System.setProperty("TEST_SLICE_SRC", "/tmp/my-app");
        try {
            String yaml = """
                    project:
                      source: ${TEST_SLICE_SRC}
                      output: /tmp/my-app-out
                    cutpoint: com.acme.Service#run(String)
                    """;
            SlicerConfig cfg = new YamlConfigLoader().loadFromString(yaml);
            assertEquals("/tmp/my-app", cfg.getProject().getSource());
            assertEquals(1, cfg.resolvedCutpoints().size());
            assertEquals("com.acme.Service#run(String)", cfg.resolvedCutpoints().get(0));
        } finally {
            System.clearProperty("TEST_SLICE_SRC");
        }
    }

    @Test
    void rejectsMissingCutpoints() {
        String yaml = """
                project:
                  source: ./a
                  output: ./b
                """;
        assertThrows(IllegalArgumentException.class, () -> new YamlConfigLoader().loadFromString(yaml));
    }
}
