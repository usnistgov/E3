package gov.nist.eee.validation;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import gov.nist.eee.config.E3Settings;
import gov.nist.eee.object.input.Input;
import gov.nist.eee.pipeline.uncertainty.input.DistributionType;
import gov.nist.eee.pipeline.uncertainty.input.Uncertainty;
import gov.nist.eee.util.Result;
import gov.nist.eee.validation.error.InvalidRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for {@link InputParser}. Payloads are derived from a known-good request fixture rather than written out by hand,
 * so these tests cannot drift away from the request schema.
 */
class InputParserTest {
    private ObjectMapper mapper;
    private InputParser parser;

    @BeforeEach
    void setup() {
        // Mirrors the CLI's mapper, which in turn mirrors the web application's Jackson configuration.
        mapper = JsonMapper.builder()
                .configure(MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS, true)
                .configure(DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY, true)
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
                .configure(SerializationFeature.FAIL_ON_EMPTY_BEANS, false)
                .visibility(PropertyAccessor.ALL, JsonAutoDetect.Visibility.ANY)
                .build();

        parser = new InputParser(mapper, E3Settings.from(Map.of()));
    }

    private static String sampleRequest() throws IOException {
        try (InputStream stream = InputParserTest.class.getResourceAsStream("/sample-request.json")) {
            assertNotNull(stream, "the sample request fixture is missing");
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** A fresh mutable copy of the known-good request. */
    private ObjectNode baseRequest() throws IOException {
        return (ObjectNode) mapper.readTree(sampleRequest());
    }

    private static Input valueOf(Result<Input, ?> result) {
        assertInstanceOf(Result.Success.class, result, "expected a successful parse");
        var success = (Result.Success<Input, ?>) result;
        return success.value();
    }

    /**
     * The request names the analysis "analysisObject" while the record component is "analysis". Binding the whole request
     * straight onto Input therefore fails, which is the reason this parser exists.
     */
    @Test
    void bindsAnalysisObjectOntoTheAnalysisRecord() throws IOException {
        var input = valueOf(parser.parse(sampleRequest()));

        assertNotNull(input.analysis(), "analysisObject should have bound onto analysis");
        assertEquals(2, input.analysis().studyPeriod());
        assertEquals(0, input.analysis().baseAlternative());
        assertEquals(3, input.alternativeObjects().size());
        assertEquals(9, input.bcnObjects().size());
    }

    /**
     * The schema requires "numberOfAlternatives" inside analysisObject, but no record component binds it. Failing on
     * unknown properties would therefore reject every valid request, so it is ignored, exactly as on the web path.
     */
    @Test
    void ignoresTheSchemaRequiredNumberOfAlternatives() throws IOException {
        var request = baseRequest();
        assertTrue(request.at("/analysisObject/numberOfAlternatives").isNumber(),
                "the fixture should exercise this key");

        var input = valueOf(parser.parse(mapper.writeValueAsString(request)));
        assertNotNull(input.analysis(), "the request should still bind");
    }

    @Test
    void rejectsARequestThatViolatesTheSchema() throws IOException {
        var request = baseRequest();
        ((ObjectNode) request.get("analysisObject")).remove("studyPeriod");

        var result = parser.parse(mapper.writeValueAsString(request));

        var failure = assertInstanceOf(Result.Failure.class, result, "a missing studyPeriod should fail validation");
        assertTrue(failure.error().toString().contains("studyPeriod"),
                "the violation should name the offending property, but was: " + failure.error());
    }

    /**
     * A body that is not JSON cannot be interpreted at all, which is a different failure from a body the schema
     * rejects: it is thrown rather than reported as a set of violations.
     */
    @Test
    void throwsOnABodyThatIsNotJson() {
        assertThrows(InvalidRequestException.class, () -> parser.parse("this is not json"));
    }

    /** A required property present but null is a schema violation, because the schema requires an array there. */
    @Test
    void reportsANullRequiredPropertyAsASchemaViolation() throws IOException {
        var request = baseRequest();
        request.putNull("bcnObjects");

        assertInstanceOf(Result.Failure.class, parser.parse(mapper.writeValueAsString(request)));
    }

    /**
     * A disabled feature contributes neither a schema nor a binding, so its key is unknown and dropped rather than bound.
     */
    @Test
    void bindsExtensionsOnlyForEnabledFeatures() throws IOException {
        var request = baseRequest();
        var analysis = request.putArray("uncertainty").addObject();
        analysis.put("id", 0);
        analysis.put("seed", 1);
        var variable = analysis.putArray("variables").addObject();
        variable.put("variable", "bcn0");
        variable.put("distribution", "Uniform");
        // The record component is a list of lists, so each argument is wrapped.
        variable.putArray("distributionArgs").addArray().add(1).add(2);
        var payload = mapper.writeValueAsString(request);

        var enabled = new InputParser(mapper, E3Settings.from(Map.of("E3_ENABLE_UNCERTAINTY", "true")));
        var disabled = new InputParser(mapper, E3Settings.from(Map.of("E3_ENABLE_UNCERTAINTY", "false")));

        var withFeature = valueOf(enabled.parse(payload));
        assertTrue(withFeature.extensions().containsKey("uncertainty"), "an enabled extension should be bound");

        // The extension declares a List container, so it binds to a list of records, which is what the pipeline reads.
        @SuppressWarnings("unchecked") var uncertainties =
                (List<Uncertainty>) withFeature.extensions().get("uncertainty");
        assertEquals(1, uncertainties.size());
        assertEquals(DistributionType.UNIFORM, uncertainties.get(0).variables().get(0).distribution());
        assertEquals("bcn0", uncertainties.get(0).variables().get(0).variable());

        var withoutFeature = valueOf(disabled.parse(payload));
        assertTrue(withoutFeature.extensions().isEmpty(), "a disabled extension should not be bound");
    }
}