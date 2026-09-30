package gov.nist.eee.object;

import gov.nist.eee.config.E3Settings;
import gov.nist.eee.config.Feature;
import gov.nist.eee.pipeline.sensitivity.input.Sensitivity;
import gov.nist.eee.pipeline.uncertainty.input.Uncertainty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The optional parts of a request, replacing the {@link java.util.ServiceLoader} based plugin discovery. The key is the
 * property name a request uses, and is the same key the extension's {@link InputExtension} annotation declares.
 *
 * <p>Deliberately free of Jackson: the consumer is expected to turn {@link InputExtensionSpec#container()} into
 * whatever type its own binder needs, and to apply {@link InputExtensionSpec#schema()} to the matching request node.
 */
public final class InputExtensionRegistry {
    private static final Logger logger = LoggerFactory.getLogger(InputExtensionRegistry.class);

    /**
     * One optional request part.
     *
     * @param type      The class the extension is bound to, named by the {@link InputExtension} annotation.
     * @param container The container the value sits in, or {@link Void} when the value is not a collection.
     * @param schema    Supplies the JSON schema stream for the value. May be {@code null} when the resource is absent.
     */
    public record InputExtensionSpec(Class<?> type, Class<?> container, Supplier<InputStream> schema) {
    }

    /**
     * A known extension class and the feature that has to be enabled for it to be registered.
     *
     * @param type    The extension class, required to carry an {@link InputExtension} annotation.
     * @param feature The feature gating this extension, or {@code null} when the extension is always available.
     */
    private record Registered(Class<?> type, Feature feature) {
    }

    private static final List<Registered> REGISTRATIONS = List.of(
            new Registered(Sensitivity.class, Feature.SENSITIVITY),
            new Registered(Uncertainty.class, Feature.UNCERTAINTY)
    );

    private InputExtensionRegistry() {
    }

    /**
     * The extensions enabled by the current process settings.
     *
     * @return An immutable map of extension key to extension, empty when no optional feature is available.
     */
    public static Map<String, InputExtensionSpec> specs() {
        return specs(E3Settings.getInstance());
    }

    /**
     * The extensions enabled by the given settings.
     *
     * @param settings The settings deciding which optional features are available.
     * @return An immutable map of extension key to extension, empty when no optional feature is available.
     */
    public static Map<String, InputExtensionSpec> specs(final E3Settings settings) {
        var result = new LinkedHashMap<String, InputExtensionSpec>();

        for (var registration : REGISTRATIONS) {
            if (registration.feature() != null && !isEnabled(settings, registration.feature())) {
                logger.debug("Feature {} is disabled, skipping the {} extension", registration.feature().variable(),
                        registration.type().getSimpleName());
                continue;
            }

            var annotation = registration.type().getAnnotation(InputExtension.class);
            if (annotation == null)
                throw new IllegalStateException(registration.type().getName() + " is not annotated with @InputExtension");

            result.put(annotation.key(), new InputExtensionSpec(
                    registration.type(),
                    annotation.container(),
                    () -> registration.type().getResourceAsStream(annotation.schema())
            ));
        }

        return Map.copyOf(result);
    }

    private static boolean isEnabled(final E3Settings settings, final Feature feature) {
        return switch (feature) {
            case UNCERTAINTY -> settings.uncertainty();
            case SENSITIVITY -> settings.sensitivity();
            case EDGES -> settings.edges();
        };
    }
}
