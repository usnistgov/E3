package gov.nist.eee.web.config;

import gov.nist.eee.E3;
import gov.nist.eee.config.E3Settings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.info.BuildProperties;
import org.springframework.stereotype.Component;

@Component
public class E3WarmupRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(E3WarmupRunner.class);

    private final BuildProperties buildProperties;

    public E3WarmupRunner(BuildProperties buildProperties) {
        this.buildProperties = buildProperties;
    }

    /**
     * Builds and discards one {@code E3} at startup, so that a misconfigured engine fails the boot rather than the first
     * request that happens to arrive.
     *
     * <p>{@link gov.nist.eee.pipeline.PipelineRegistry} asserts at construction that every {@code @Pipeline} dependency
     * resolves against the registered set, naming the offending edge. That is the failure this surfaces: a feature flag that
     * disables a pipeline another one depends on would otherwise take down an analysis mid-flight instead of refusing to
     * start.
     *
     * <p>The instance is discarded because an {@code E3} is single-use by design — pipelines hold mutable cell state that
     * {@code setup} wires up, which is why the API constructs one per request — and because construction leaks no threads.
     */
    @Override
    public void run(ApplicationArguments args) {
        log.info("Starting E3 web version {}", buildProperties.getVersion());

        var settings = E3Settings.getInstance();
        new E3(settings);

        log.info("E3 engine warmed up. uncertainty={}, sensitivity={}, edges={}", settings.uncertainty(),
                settings.sensitivity(), settings.edges());
    }
}