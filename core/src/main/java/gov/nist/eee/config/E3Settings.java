package gov.nist.eee.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;

/**
 * The runtime configuration of E3, read once from the environment. Every value has a default baked in so that an
 * absent variable is not an error, and an unparseable value falls back to that default rather than failing startup.
 */
public record E3Settings(
        boolean uncertainty,
        boolean sensitivity,
        boolean edges,
        int uncertaintyMaxIterations,
        int uncertaintyMinIterations,
        int uncertaintyStride,
        double uncertaintyTolerance,
        int sensitivityMaxIterations
) {
    private static final Logger logger = LoggerFactory.getLogger(E3Settings.class);

    /**
     * The settings for the currently running process.
     */
    private static final E3Settings INSTANCE = from(System.getenv());

    /**
     * The settings for the currently running process, read once on first access.
     *
     * @return The process wide settings.
     */
    public static E3Settings getInstance() {
        return INSTANCE;
    }

    /**
     * Reads the settings from the given environment. Unset or unparseable variables fall back to their default.
     *
     * @param environment The environment to read, typically {@link System#getenv()}.
     * @return The settings described by the given environment.
     */
    public static E3Settings from(final Map<String, String> environment) {
        return new E3Settings(
                enabled(environment, Feature.UNCERTAINTY),
                enabled(environment, Feature.SENSITIVITY),
                enabled(environment, Feature.EDGES),
                integer(environment, "E3_UNCERTAINTY_MAX_ITERATIONS", 10000),
                integer(environment, "E3_UNCERTAINTY_MIN_ITERATIONS", 500),
                integer(environment, "E3_UNCERTAINTY_STRIDE", 100),
                decimal(environment, "E3_UNCERTAINTY_TOLERANCE", 0.0001),
                integer(environment, "E3_SENSITIVITY_MAX_ITERATIONS", 10000)
        );
    }

    private static boolean enabled(final Map<String, String> environment, final Feature feature) {
        var value = environment.get(feature.variable());

        if (value == null || value.isBlank()) return feature.enabledByDefault();

        var parsed = parseBoolean(value);
        if (parsed == null)
            logger.warn("{} is \"{}\", which is not a boolean. Falling back to {}.", feature.variable(), value,
                    feature.enabledByDefault());

        return parsed == null ? feature.enabledByDefault() : parsed;
    }

    private static Boolean parseBoolean(final String value) {
        if (value.equalsIgnoreCase("true")) return true;
        if (value.equalsIgnoreCase("false")) return false;
        return null;
    }

    private static int integer(final Map<String, String> environment, final String variable, final int fallback) {
        var value = environment.get(variable);

        if (value == null || value.isBlank()) return fallback;

        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            logger.warn("{} is \"{}\", which is not an integer. Falling back to {}.", variable, value, fallback);
            return fallback;
        }
    }

    private static double decimal(final Map<String, String> environment, final String variable, final double fallback) {
        var value = environment.get(variable);

        if (value == null || value.isBlank()) return fallback;

        try {
            return Double.parseDouble(value.trim());
        } catch (NumberFormatException e) {
            logger.warn("{} is \"{}\", which is not a number. Falling back to {}.", variable, value, fallback);
            return fallback;
        }
    }
}
