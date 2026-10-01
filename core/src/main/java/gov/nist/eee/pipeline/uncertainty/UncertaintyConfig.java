package gov.nist.eee.pipeline.uncertainty;

import gov.nist.eee.config.E3Settings;

public record UncertaintyConfig(int maxIterations, int minIterations, int stride, double tolerance) {
    /**
     * Reads the iteration bounds for the uncertainty loop from the given settings.
     *
     * @param settings The settings to read.
     * @return The uncertainty configuration described by the given settings.
     */
    public static UncertaintyConfig from(final E3Settings settings) {
        return new UncertaintyConfig(
                settings.uncertaintyMaxIterations(),
                settings.uncertaintyMinIterations(),
                settings.uncertaintyStride(),
                settings.uncertaintyTolerance()
        );
    }
}
