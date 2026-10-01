package gov.nist.eee.web.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import gov.nist.eee.config.E3Settings;
import gov.nist.eee.validation.InputParser;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class E3RequestParserConfig {
    /**
     * The request parser, built once at startup and shared by every request thread.
     *
     * <p>This replaces building a validator per request, which parsed the request schema and both enabled extension
     * schemas on every single call. {@link InputParser} is immutable once constructed and its validators are safe to share
     * — verified by {@code InputParserConcurrencyTest} in the validation module — so there is nothing per-request about it.
     *
     * <p>It is a {@code @Bean} here rather than {@code @Component} on {@code InputParser} itself because that class lives in
     * {@code gov.nist.eee.validation}, outside the component scan rooted at this application, and because it is also used by
     * the command line client, which has no Spring.
     *
     * @param mapper The application's mapper. Request binding depends on its configuration: it must ignore unknown
     *               properties, otherwise the schema-required but unbound {@code numberOfAlternatives} key rejects every
     *               valid request.
     * @return A parser bound to the process settings, so a feature disabled by the environment contributes neither a
     * schema nor a binding.
     */
    @Bean
    public InputParser inputParser(ObjectMapper mapper) {
        return new InputParser(mapper, E3Settings.getInstance());
    }
}