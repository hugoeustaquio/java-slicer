package com.javaslicer.cli;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.javaslicer.config.SlicerConfig;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Loads and validates {@code java-slicer.yml}, supporting {@code ${ENV_VAR}} interpolation.
 */
public final class YamlConfigLoader {
    private static final Pattern ENV_VAR_PATTERN = Pattern.compile("\\$\\{([A-Za-z0-9_]+)}");

    private final ObjectMapper mapper;

    public YamlConfigLoader() {
        this.mapper = new ObjectMapper(new YAMLFactory());
        this.mapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);
    }

    public SlicerConfig load(Path configPath) throws IOException {
        if (!Files.isRegularFile(configPath)) {
            throw new IllegalArgumentException("Configuration file not found: " + configPath);
        }
        String raw = Files.readString(configPath, StandardCharsets.UTF_8);
        String interpolated = interpolateEnvVars(raw);
        SlicerConfig config = mapper.readValue(interpolated, SlicerConfig.class);
        validate(config);
        return config;
    }

    public SlicerConfig loadFromString(String yamlContent) throws IOException {
        String interpolated = interpolateEnvVars(yamlContent);
        SlicerConfig config = mapper.readValue(interpolated, SlicerConfig.class);
        validate(config);
        return config;
    }

    public void validate(SlicerConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("Configuration file is empty.");
        }
        if (config.getProject() == null || isBlank(config.getProject().getSource())) {
            throw new IllegalArgumentException("project.source must be configured.");
        }
        if (isBlank(config.getProject().getOutput())) {
            throw new IllegalArgumentException("project.output must be configured.");
        }
        if (config.resolvedCutpoints().isEmpty()) {
            throw new IllegalArgumentException("At least one cutpoint must be configured under 'cutpoints' or 'cutpoint'.");
        }
    }

    private String interpolateEnvVars(String input) {
        Matcher m = ENV_VAR_PATTERN.matcher(input);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String varName = m.group(1);
            String value = System.getenv(varName);
            if (value == null) {
                value = System.getProperty(varName, m.group(0));
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(value));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
