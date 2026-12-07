package com.javaslicer.cli;

import com.javaslicer.config.SlicerConfig;
import com.javaslicer.core.SlicePipeline;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.file.Path;
import java.util.concurrent.Callable;

@Command(
        name = "java-slicer",
        mixinStandardHelpOptions = true,
        version = "java-slicer 0.1.0-SNAPSHOT",
        description = "Extract minimal, compilable, and runnable Java vertical slices from Maven/Gradle projects.",
        subcommands = {
                JavaSlicerCli.SliceCommand.class,
                JavaSlicerCli.ValidateCommand.class,
                JavaSlicerCli.ExplainCommand.class
        }
)
public final class JavaSlicerCli implements Runnable {

    public static void main(String[] args) {
        int exitCode = new CommandLine(new JavaSlicerCli()).execute(args);
        System.exit(exitCode);
    }

    @Override
    public void run() {
        CommandLine.usage(this, System.out);
    }

    @Command(name = "slice", description = "Slice a target Java project according to a YAML configuration file.")
    static final class SliceCommand implements Callable<Integer> {
        @Option(names = {"-c", "--config"}, required = true, description = "Path to java-slicer.yml configuration file.")
        Path configPath;

        @Option(names = {"-o", "--output"}, description = "Override project.output directory.")
        String outputOverride;

        @Option(names = {"--dry-run"}, description = "Analyze and print slice report without emitting files.")
        boolean dryRun;

        @Override
        public Integer call() throws Exception {
            SlicerConfig config = new YamlConfigLoader().load(configPath);
            if (outputOverride != null && !outputOverride.isBlank()) {
                config.getProject().setOutput(outputOverride);
            }

            SlicePipeline pipeline = PipelineFactory.createDefaultPipeline();
            SlicePipeline.SliceResult result = pipeline.execute(config, dryRun);

            if (dryRun) {
                System.out.println(result.reportMarkdown());
                return 0;
            }

            System.out.println("Slice generated at: " + Path.of(config.getProject().getOutput()).toAbsolutePath());
            if (result.reportPath() != null) {
                System.out.println("Report written to:  " + result.reportPath());
            }
            if (config.getVerification().isCompileOutput()) {
                System.out.println("Verification:       " + (result.verification().success() ? "PASSED" : "FAILED"));
                return result.verification().success() ? 0 : 2;
            }
            return 0;
        }
    }

    @Command(name = "validate", description = "Validate YAML configuration and verify cutpoints resolve in the target project.")
    static final class ValidateCommand implements Callable<Integer> {
        @Option(names = {"-c", "--config"}, required = true, description = "Path to java-slicer.yml configuration file.")
        Path configPath;

        @Override
        public Integer call() throws Exception {
            SlicerConfig config = new YamlConfigLoader().load(configPath);
            SlicePipeline pipeline = PipelineFactory.createDefaultPipeline();
            SlicePipeline.SliceResult result = pipeline.execute(config, true);
            System.out.println("Configuration is valid. Cutpoints resolved cleanly.");
            System.out.println("Kept project types: " + result.keepSet().keptProjectTypeFqns(result.graph()).size());
            return 0;
        }
    }

    @Command(name = "explain", description = "Explain why a specific class FQN was included in the slice.")
    static final class ExplainCommand implements Callable<Integer> {
        @Option(names = {"-c", "--config"}, required = true, description = "Path to java-slicer.yml configuration file.")
        Path configPath;

        @Option(names = {"-t", "--target"}, required = true, description = "Fully qualified class name to explain.")
        String targetFqn;

        @Override
        public Integer call() throws Exception {
            SlicerConfig config = new YamlConfigLoader().load(configPath);
            SlicePipeline pipeline = PipelineFactory.createDefaultPipeline();
            System.out.println(pipeline.explain(config, targetFqn));
            return 0;
        }
    }
}
