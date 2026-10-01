package gov.nist.eee.pipeline;

import gov.nist.eee.config.E3Settings;

/**
 * Implemented by a pipeline that needs the process settings to configure itself. {@link E3#setup} detects this interface and
 * calls {@link #setupSettings(E3Settings)} before {@link IPipeline#setup}, so a pipeline can read its configuration during
 * setup rather than in a field initializer, which would run before any settings were available.
 */
public interface IWithSettings {
    /**
     * Configures this pipeline from the given settings.
     *
     * @param settings The settings of the current analysis, never {@code null}.
     */
    void setupSettings(E3Settings settings);
}
