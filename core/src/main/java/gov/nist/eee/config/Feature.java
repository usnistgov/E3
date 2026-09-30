package gov.nist.eee.config;

/**
 * The optional E3 features that can be switched off through the environment. Core chain stages (quantity, values,
 * residualvalue, discounted, required, optional, baseline-measure, measure) are deliberately not listed here, they are
 * always present.
 */
public enum Feature {
    UNCERTAINTY("E3_ENABLE_UNCERTAINTY", true),
    SENSITIVITY("E3_ENABLE_SENSITIVITY", true),
    EDGES("E3_ENABLE_EDGES", true);

    private final String variable;
    private final boolean enabledByDefault;

    Feature(final String variable, final boolean enabledByDefault) {
        this.variable = variable;
        this.enabledByDefault = enabledByDefault;
    }

    /**
     * The environment variable that controls this feature.
     *
     * @return The name of the environment variable.
     */
    public String variable() {
        return variable;
    }

    /**
     * Whether this feature is enabled when its environment variable is absent or unparseable.
     *
     * @return The default state of this feature.
     */
    public boolean enabledByDefault() {
        return enabledByDefault;
    }
}
