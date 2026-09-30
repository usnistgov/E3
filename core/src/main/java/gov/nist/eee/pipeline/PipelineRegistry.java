package gov.nist.eee.pipeline;

import gov.nist.eee.config.E3Settings;
import gov.nist.eee.config.Feature;
import gov.nist.eee.pipeline.discounted.DiscountedPipeline;
import gov.nist.eee.pipeline.edges.EdgesBaselinePipeline;
import gov.nist.eee.pipeline.edges.EdgesPipeline;
import gov.nist.eee.pipeline.measures.BaselineMeasurePipeline;
import gov.nist.eee.pipeline.measures.MeasureSummaryPipeline;
import gov.nist.eee.pipeline.optional.OptionalCashflowPipeline;
import gov.nist.eee.pipeline.quantity.QuantityPipeline;
import gov.nist.eee.pipeline.required.RequiredCashflowPipeline;
import gov.nist.eee.pipeline.residualvalue.ResidualValuePipeline;
import gov.nist.eee.pipeline.sensitivity.SensitivityPipeline;
import gov.nist.eee.pipeline.uncertainty.UncertaintyPipeline;
import gov.nist.eee.pipeline.value.ValuePipeline;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * The pipelines E3 can run, replacing the {@link java.util.ServiceLoader} based plugin discovery. Pipelines are listed
 * in topological order, leaf first, and filtered by the enabled {@link Feature}s.
 *
 * <p>Instances, not classes: a pipeline holds mutable cell state that {@link E3#setup} wires up, and an {@code E3} is
 * constructed per request. Every call to {@link #pipelines()} therefore hands out fresh instances so that concurrent
 * requests never share pipeline state.
 */
public final class PipelineRegistry {
    private static final Logger logger = LoggerFactory.getLogger(PipelineRegistry.class);

    /**
     * A pipeline class and the feature that has to be enabled for it to be registered. The two edge pipelines share one
     * feature because {@link EdgesPipeline} declares a dependency on {@link EdgesBaselinePipeline}.
     *
     * @param type   The pipeline class, required to have a no argument constructor.
     * @param feature The feature gating this pipeline, or {@code null} when the pipeline is part of the core chain.
     */
    private record Registered(Class<? extends IPipeline<?>> type, Feature feature) {
    }

    /**
     * All known pipelines in topological order, leaf first. A pipeline only ever appears after everything it declares a
     * dependency on.
     */
    private static final List<Registered> REGISTRATIONS = List.of(
            new Registered(QuantityPipeline.class, null),
            new Registered(ValuePipeline.class, null),
            new Registered(ResidualValuePipeline.class, null),
            new Registered(DiscountedPipeline.class, null),
            new Registered(RequiredCashflowPipeline.class, null),
            new Registered(OptionalCashflowPipeline.class, null),
            new Registered(BaselineMeasurePipeline.class, null),
            new Registered(MeasureSummaryPipeline.class, null),
            new Registered(EdgesBaselinePipeline.class, Feature.EDGES),
            new Registered(EdgesPipeline.class, Feature.EDGES),
            new Registered(SensitivityPipeline.class, Feature.SENSITIVITY),
            new Registered(UncertaintyPipeline.class, Feature.UNCERTAINTY)
    );

    private PipelineRegistry() {
    }

    /**
     * Creates the pipelines enabled by the current process settings.
     *
     * @return A fresh list of pipelines, in topological order.
     */
    public static List<IPipeline<?>> pipelines() {
        return pipelines(E3Settings.getInstance());
    }

    /**
     * Creates the pipelines enabled by the given settings.
     *
     * @param settings The settings deciding which optional features are available.
     * @return A fresh list of pipelines, in topological order.
     */
    public static List<IPipeline<?>> pipelines(final E3Settings settings) {
        // LinkedHashMap so the result keeps the topological order of REGISTRATIONS.
        var enabled = new LinkedHashMap<Class<?>, Registered>();

        for (var registration : REGISTRATIONS) {
            if (registration.feature() != null && !isEnabled(settings, registration.feature())) {
                logger.debug("Feature {} is disabled, skipping {}", registration.feature().variable(),
                        registration.type().getSimpleName());
                continue;
            }

            if (enabled.put(registration.type(), registration) != null)
                throw new IllegalStateException("Pipeline " + registration.type().getName()
                        + " is registered more than once");
        }

        verifyDependenciesResolve(enabled);

        var result = new ArrayList<IPipeline<?>>(enabled.size());
        for (var registration : enabled.values()) result.add(instantiate(registration.type()));

        return result;
    }

    private static IPipeline<?> instantiate(final Class<? extends IPipeline<?>> type) {
        try {
            return type.getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not instantiate pipeline " + type.getName()
                    + ", it needs a public no argument constructor", e);
        }
    }

    private static boolean isEnabled(final E3Settings settings, final Feature feature) {
        return switch (feature) {
            case UNCERTAINTY -> settings.uncertainty();
            case SENSITIVITY -> settings.sensitivity();
            case EDGES -> settings.edges();
        };
    }

    /**
     * Fails if a registered pipeline declares a dependency on a pipeline that is not registered. Without this a dangling
     * edge surfaces as a {@code NullPointerException} inside {@link E3#setup} instead of here, naming the pipeline that
     * could not be satisfied.
     *
     * @param enabled The registered pipelines, keyed by class.
     */
    private static void verifyDependenciesResolve(final LinkedHashMap<Class<?>, Registered> enabled) {
        for (var type : enabled.keySet()) {
            var annotation = type.getAnnotation(Pipeline.class);
            if (annotation == null)
                throw new IllegalStateException(type.getName() + " is not annotated with @Pipeline");

            verifyEdgesResolve(type, annotation.name(), "dependencies", annotation.dependencies(), enabled);
            verifyEdgesResolve(type, annotation.name(), "inputDependencies", annotation.inputDependencies(), enabled);
        }
    }

    private static void verifyEdgesResolve(final Class<?> type, final String name, final String member,
                                           final Class<?>[] dependencies, final LinkedHashMap<Class<?>, Registered> enabled) {
        for (var dependency : dependencies) {
            if (!enabled.containsKey(dependency))
                throw new IllegalStateException("Pipeline \"" + name + "\" (" + type.getName() + ") declares "
                        + member + " \"" + dependency.getSimpleName() + "\", which is not registered. Either the "
                        + "dependency is not annotated with @Pipeline or the feature enabling it is disabled.");
        }
    }
}
