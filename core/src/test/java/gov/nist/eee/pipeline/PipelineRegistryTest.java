package gov.nist.eee.pipeline;

import gov.nist.eee.E3;
import gov.nist.eee.config.E3Settings;
import gov.nist.eee.object.InputExtensionRegistry;
import gov.nist.eee.object.input.Alternative;
import gov.nist.eee.object.input.Analysis;
import gov.nist.eee.object.input.Bcn;
import gov.nist.eee.object.input.BcnSubType;
import gov.nist.eee.object.input.BcnType;
import gov.nist.eee.object.input.Input;
import gov.nist.eee.object.input.TimestepComp;
import gov.nist.eee.object.input.TimestepValue;
import gov.nist.eee.output.OutputMapperRegistry;
import gov.nist.eee.pipeline.edges.EdgesPipeline;
import gov.nist.eee.pipeline.uncertainty.UncertaintyConfig;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for the pipeline registry that replaced service loader based plugin discovery, and for the settings that gate
 * the optional features.
 */
class PipelineRegistryTest {
    private static final E3Settings ALL_ENABLED = E3Settings.from(Map.of());

    @Test
    void allPipelinesAreRegistered() {
        var pipelines = PipelineRegistry.pipelines(ALL_ENABLED);
        var names = pipelines.stream()
                .map(pipeline -> pipeline.getClass().getAnnotation(Pipeline.class).name())
                .toList();

        assertEquals(List.of("quantity", "values", "residualvalue", "discounted", "required", "optional",
                "baseline-measure", "measure", "edges-baseline", "edges", "sensitivity", "uncertainty"), names);
    }

    /**
     * An {@code E3} is constructed per request, so two calls must not hand out the same pipeline instances.
     */
    @Test
    void everyCallReturnsFreshInstances() {
        var first = PipelineRegistry.pipelines(ALL_ENABLED);
        var second = PipelineRegistry.pipelines(ALL_ENABLED);

        assertEquals(first.size(), second.size());
        for (int i = 0; i < first.size(); i++)
            assertNotSame(first.get(i), second.get(i),
                    "pipeline " + first.get(i).getClass().getSimpleName() + " is shared between calls");
    }

    @Test
    void pipelinesAreListedAfterTheirDependencies() {
        var seen = new ArrayList<Class<?>>();

        for (var pipeline : PipelineRegistry.pipelines(ALL_ENABLED)) {
            var type = pipeline.getClass();
            for (var dependency : type.getAnnotation(Pipeline.class).dependencies())
                assertTrue(seen.contains(dependency), type.getSimpleName() + " is listed before its dependency "
                        + dependency.getSimpleName());
            seen.add(type);
        }
    }

    @Test
    void disabledFeaturesDropTheirPipelines() {
        assertEquals(10, PipelineRegistry.pipelines(E3Settings.from(Map.of("E3_ENABLE_EDGES", "false"))).size());
        assertEquals(11, PipelineRegistry.pipelines(E3Settings.from(Map.of("E3_ENABLE_SENSITIVITY", "false"))).size());
        assertEquals(11, PipelineRegistry.pipelines(E3Settings.from(Map.of("E3_ENABLE_UNCERTAINTY", "false"))).size());
        assertEquals(8, PipelineRegistry.pipelines(E3Settings.from(Map.of(
                "E3_ENABLE_EDGES", "false",
                "E3_ENABLE_SENSITIVITY", "false",
                "E3_ENABLE_UNCERTAINTY", "false"))).size());
    }

    /**
     * Dropping {@code EdgesPipeline} but keeping its dependency would leave a dangling edge, which has to fail loudly.
     */
    @Test
    void danglingDependencyIsRejected() {
        var enabled = PipelineRegistry.pipelines(E3Settings.from(Map.of("E3_ENABLE_EDGES", "false")));

        assertFalse(enabled.stream().anyMatch(pipeline -> pipeline instanceof EdgesPipeline));

        for (var pipeline : enabled) {
            for (var dependency : pipeline.getClass().getAnnotation(Pipeline.class).dependencies())
                assertTrue(enabled.stream().anyMatch(p -> p.getClass().equals(dependency)),
                        pipeline.getClass().getSimpleName() + " depends on the unregistered "
                                + dependency.getSimpleName());
        }
    }

    @Test
    void everyPipelineOutputMapperIsRegistered() {
        assertEquals(7, OutputMapperRegistry.mappers().size());

        for (var pipeline : PipelineRegistry.pipelines(ALL_ENABLED)) {
            var annotation = pipeline.getClass().getAnnotation(OutputMapper.class);
            if (annotation == null) continue;
            assertDoesNotThrow(() -> OutputMapperRegistry.mapper(annotation.value()),
                    "no output mapper registered for " + annotation.value().getName());
        }
    }

    @Test
    void unknownOutputMapperIsRejected() {
        assertThrows(IllegalStateException.class, () -> OutputMapperRegistry.mapper(String.class));
    }

    @Test
    void inputExtensionsFollowTheirFeatures() {
        var all = InputExtensionRegistry.specs(ALL_ENABLED);

        assertEquals(2, all.size());
        assertTrue(all.containsKey("uncertainty"));
        assertTrue(all.containsKey("sensitivityObjects"));

        for (var spec : all.values())
            assertNotNull(spec.schema().get(), "schema resource missing for " + spec.type().getName());

        assertFalse(InputExtensionRegistry.specs(E3Settings.from(Map.of("E3_ENABLE_UNCERTAINTY", "false")))
                .containsKey("uncertainty"));
        assertFalse(InputExtensionRegistry.specs(E3Settings.from(Map.of("E3_ENABLE_SENSITIVITY", "false")))
                .containsKey("sensitivityObjects"));
        assertTrue(InputExtensionRegistry.specs(E3Settings.from(Map.of(
                "E3_ENABLE_UNCERTAINTY", "false",
                "E3_ENABLE_SENSITIVITY", "false"))).isEmpty());
    }

    @Test
    void settingsFallBackToDefaults() {
        assertTrue(E3Settings.from(Map.of()).uncertainty());
        assertTrue(E3Settings.from(Map.of("E3_ENABLE_EDGES", "true")).edges());
        assertFalse(E3Settings.from(Map.of("E3_ENABLE_EDGES", "FALSE")).edges());

        // Unparseable values must not take the process down, they fall back and warn.
        assertTrue(E3Settings.from(Map.of("E3_ENABLE_EDGES", "yes")).edges());
        assertEquals(10000, E3Settings.from(Map.of("E3_UNCERTAINTY_MAX_ITERATIONS", "abc")).uncertaintyMaxIterations());
        assertEquals(500, E3Settings.from(Map.of("E3_UNCERTAINTY_MIN_ITERATIONS", "")).uncertaintyMinIterations());

        assertEquals(42, E3Settings.from(Map.of("E3_UNCERTAINTY_MAX_ITERATIONS", " 42 ")).uncertaintyMaxIterations());
        assertEquals(0.25, E3Settings.from(Map.of("E3_UNCERTAINTY_TOLERANCE", "0.25")).uncertaintyTolerance());
    }

    @Test
    void e3AnalyzesThroughTheRegistry() {
        var requested = List.of("quantity", "values", "residualvalue", "discounted", "required", "optional",
                "baseline-measure", "measure", "edges", "edges-baseline");

        var result = new E3().analyze(sampleInput(requested));

        for (var name : requested) {
            assertTrue(result.containsKey(name), "missing output key " + name);
            assertNotNull(result.get(name), "null output for " + name);
        }
    }

    /**
     * Constructing an {@code E3} used to start a directory watcher thread and register a shutdown hook, so every request
     * leaked two threads. Nothing on the construction path may start a thread any more.
     */
    @Test
    void e3ConstructionStartsNoThreads() throws InterruptedException {
        var before = liveThreads();

        for (int i = 0; i < 100; i++) new E3();

        Thread.sleep(500);
        var after = liveThreads();

        assertEquals(before.size(), after.size(), "constructing 100 E3 instances started threads: " + after);
    }

    /**
     * {@code config.yml} used to be watched by a JDK {@code WatchService} thread started from {@code Watcher}'s
     * constructor. That class is gone, and its thread was unnamed, so it can only be detected by inspecting stack traces
     * rather than thread names. This catches the regression where the watcher is reintroduced, not just the case where it
     * leaks per request.
     */
    @Test
    void noWatcherThreadExists() throws InterruptedException {
        new E3();
        Thread.sleep(500);

        for (var entry : Thread.getAllStackTraces().entrySet()) {
            if (!entry.getKey().isAlive()) continue;
            for (var frame : entry.getKey().getStackTrace())
                assertFalse(frame.getClassName().startsWith("gov.nist.eee.fileutils"),
                        "a file watcher thread is alive: " + entry.getKey().getName());
        }
    }

    /**
     * {@link UncertaintyConfig} is the only bridge from {@link E3Settings} to the uncertainty loop, so a wiring mistake
     * there would silently run the loop on the in-code defaults rather than the configured ones.
     */
    @Test
    void uncertaintyConfigFollowsTheSettings() {
        var settings = E3Settings.from(Map.of(
                "E3_UNCERTAINTY_MAX_ITERATIONS", "42",
                "E3_UNCERTAINTY_MIN_ITERATIONS", "7",
                "E3_UNCERTAINTY_STRIDE", "3",
                "E3_UNCERTAINTY_TOLERANCE", "0.25"));

        var config = UncertaintyConfig.from(settings);

        assertEquals(42, config.maxIterations());
        assertEquals(7, config.minIterations());
        assertEquals(3, config.stride());
        assertEquals(0.25, config.tolerance());
    }

    /**
     * The defaults must keep matching the values that shipped in {@code config.yml}, since that file was the effective
     * configuration for every deployment that predates the move to environment variables.
     */
    @Test
    void uncertaintyDefaultsMatchTheFormerConfigFile() {
        var config = UncertaintyConfig.from(E3Settings.from(Map.of()));

        assertEquals(10000, config.maxIterations());
        assertEquals(500, config.minIterations());
        assertEquals(100, config.stride());
        assertEquals(0.0001, config.tolerance());
    }

    private static List<String> liveThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(Thread::isAlive)
                .filter(thread -> thread != Thread.currentThread())
                .map(Thread::getName)
                .toList();
    }

    private static Input sampleInput(final List<String> requestedOutputs) {
        return new Input(
                new Analysis(null, null, requestedOutputs, 10, TimestepValue.YEAR, TimestepComp.END_OF_YEAR,
                        true, 0.06, 0.06, 0.06, 0.06, 0.06, 0.06, 0.06, 0.06, null, 0),
                List.of(new Alternative(0, "alt 0", List.of(0, 1, 2, 3))),
                List.of(
                        bcn(0, BcnType.COST, 0),
                        bcn(1, BcnType.COST, 1),
                        bcn(2, BcnType.BENEFIT, 2),
                        bcn(3, BcnType.BENEFIT, 3)
                ),
                Map.of()
        );
    }

    private static Bcn bcn(final int id, final BcnType type, final int quantity) {
        return new Bcn(id, type, BcnSubType.DIRECT, "Bcn " + id, List.of("direct"), quantity, true, false, 5,
                false, false, null, 0.05, 100, null, null, null, null);
    }
}
