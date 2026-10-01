package gov.nist.eee.cli;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.exc.InvalidFormatException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End to end tests for the command line interface, driven through picocli the same way {@link E3Cli#main(String[])} does.
 * Every test runs a real analysis, because the interesting failures of this command are failures of the whole path from
 * request JSON to response JSON rather than failures of any one part.
 */
class E3CliTest {
    private static final JsonMapper mapper = JsonMapper.builder().build();

    private record CliResult(int exitCode, String out, String err) {
        boolean succeeded() {
            return exitCode == 0;
        }
    }

    private static CliResult run(final String... args) {
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        var commandLine = mainLine().setOut(new PrintWriter(out, true, StandardCharsets.UTF_8))
                .setErr(new PrintWriter(err, true, StandardCharsets.UTF_8));

        return new CliResult(commandLine.execute(args), out.toString(StandardCharsets.UTF_8),
                err.toString(StandardCharsets.UTF_8));
    }

    private static CommandLine mainLine() {
        return E3Cli.newCommandLine();
    }

    /**
     * Copies the shared request fixture out of the classpath into a real file, since the command reads a path rather than
     * a resource.
     */
    private static Path fixture(final Path directory) throws IOException {
        try (var in = E3CliTest.class.getResourceAsStream("/sample-request.json")) {
            assertNotNull(in, "the sample request fixture is missing");
            var target = Files.createTempFile(directory, "sample-request", ".json");
            Files.copy(in, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return target;
        }
    }

    /** The top level keys of a response, in the order they were written. */
    private static List<String> keysOf(final JsonNode node) {
        var keys = new ArrayList<String>();
        keys.addAll(node.propertyNames());
        return keys;
    }

    @Test
    void writesTheAnalysisToStandardOutput(@TempDir final Path directory) throws Exception {
        var result = run(fixture(directory).toString());

        assertTrue(result.succeeded(), "the sample request should analyze, but stderr was: " + result.err());
        assertEquals(List.of("optional", "required", "measure"), keysOf(mapper.readTree(result.out())));
    }

    /**
     * The response keys are Java field names, which only holds because the mapper sees non-public fields, exactly as the
     * web application's mapper does. An empty bean here is what previously broke serialization.
     */
    @Test
    void serializesTheValuesHeldInNonPublicFields(@TempDir final Path directory) throws Exception {
        var result = run(fixture(directory).toString());
        assertTrue(result.succeeded(), "stderr was: " + result.err());

        var required = mapper.readTree(result.out()).get("required").get(0);
        assertTrue(required.has("altId"), "each alternative should be identifiable");
        assertTrue(required.get("totalCostsNonDiscounted").isArray(),
                "a discounted cost series should serialize as an array");
        assertEquals(24, required.size() - 1, "each alternative should carry the 24 output series");
    }

    /** The second positional argument overrides outputObjects in the request. */
    @Test
    void overridesOutputObjectsFromTheCommandLine(@TempDir final Path directory) throws Exception {
        var result = run(fixture(directory).toString(), "measure");
        assertTrue(result.succeeded(), "stderr was: " + result.err());

        var json = mapper.readTree(result.out());
        assertEquals(List.of("measure"), keysOf(json));
        assertEquals(3, json.get("measure").size(), "one measure per alternative");
    }

    @Test
    void writesToTheFileGivenByTheOutputOption(@TempDir final Path directory) throws Exception {
        var target = directory.resolve("nested").resolve("result.json");
        var result = run(fixture(directory).toString(), "--output", target.toString());

        assertTrue(result.succeeded(), "stderr was: " + result.err());
        assertTrue(Files.exists(target), "the result file should have been created, including missing parent directories");
        assertEquals(List.of("optional", "required", "measure"), keysOf(mapper.readTree(Files.readString(target))));
        assertFalse(result.out().contains("totalCostsNonDiscounted"),
                "the analysis should go to the file rather than to standard output");
    }

    @Test
    void failsWhenTheOutputCannotBeWritten(@TempDir final Path directory) throws Exception {
        var result = run(fixture(directory).toString(), "--output", directory.toString());

        assertEquals(1, result.exitCode());
        assertTrue(result.err().contains("Could not write the analysis result"));
        assertFalse(result.err().contains("\tat "));
        assertTrue(result.out().isBlank());
    }

    private enum Choice {
        FIRST;

        @Override
        public String toString() {
            return "display-first";
        }
    }

    private record Binding(List<Choice> choices, int count, boolean enabled) {
    }

    private static JsonMapper cliMapper() throws Exception {
        var field = E3Cli.class.getDeclaredField("mapper");
        field.setAccessible(true);
        return (JsonMapper) field.get(new E3Cli());
    }

    @Test
    void preservesMapperBindingAndEmptyBeanBehavior() throws Exception {
        var cliMapper = cliMapper();

        var bound = cliMapper.readValue("{\"choices\":\"first\",\"numberOfAlternatives\":3}", Binding.class);

        assertEquals(List.of(Choice.FIRST), bound.choices());
        assertEquals("{}", cliMapper.writeValueAsString(new Object()));
    }

    @Test
    void usesEnumNamesRatherThanToStringForTheWireFormat() throws Exception {
        var cliMapper = cliMapper();

        assertEquals(Choice.FIRST, cliMapper.readValue("\"first\"", Choice.class));
        assertEquals("\"FIRST\"", cliMapper.writeValueAsString(Choice.FIRST));
    }

    @Test
    void defaultsExplicitNullAndMissingPrimitiveValues() throws Exception {
        var cliMapper = cliMapper();
        var explicitNull = cliMapper.readValue("{\"count\":null,\"enabled\":null}", Binding.class);
        var missing = cliMapper.readValue("{}", Binding.class);

        assertEquals(0, explicitNull.count());
        assertFalse(explicitNull.enabled());
        assertEquals(0, missing.count());
        assertFalse(missing.enabled());
    }

    @Test
    void rejectsUnknownEnumNamesAndToStringValues() throws Exception {
        var cliMapper = cliMapper();

        assertThrows(InvalidFormatException.class,
                () -> cliMapper.readValue("{\"choices\":\"unknown\"}", Binding.class));
        assertThrows(InvalidFormatException.class,
                () -> cliMapper.readValue("{\"choices\":\"display-first\"}", Binding.class));
    }

    @Test
    void failsWhenTheRequestViolatesTheSchema(@TempDir final Path directory) throws Exception {
        var request = mapper.readTree(Files.readString(fixture(directory)));
        ((ObjectNode) request.get("analysisObject")).remove("studyPeriod");
        var target = directory.resolve("invalid.json");
        Files.writeString(target, mapper.writeValueAsString(request));

        var result = run(target.toString());

        assertEquals(1, result.exitCode(), "an invalid request should report an execution failure");
        assertTrue(result.err().contains("studyPeriod"),
                "the offending property should be named, but was: " + result.err());
    }

    @Test
    void failsWhenTheRequestIsNotJson(@TempDir final Path directory) throws Exception {
        var target = directory.resolve("not-json.json");
        Files.writeString(target, "this is not json");

        var result = run(target.toString());

        assertEquals(1, result.exitCode(), "an unreadable request should report an execution failure");
        assertTrue(result.err().contains("could not be parsed"),
                "the failure should say the body was unreadable, but was: " + result.err());
    }

    @Test
    void failsWhenTheInputFileDoesNotExist(@TempDir final Path directory) {
        var missing = directory.resolve("missing.json");

        var result = run(missing.toString());

        assertNotEquals(0, result.exitCode());
        assertTrue(result.err().contains("Could not read"),
                "the failure should say the file could not be read, but was: " + result.err());
        assertFalse(result.err().contains("\tat "), "an expected failure should not print a stack trace, but was: "
                + result.err());
    }

    @Test
    void rejectsAnUnknownFeatureName(@TempDir final Path directory) throws Exception {
        var result = run(fixture(directory).toString(), "--enable", "timeTravel");

        assertEquals(2, result.exitCode(), "an unknown feature is a usage error");
        assertTrue(result.err().contains("Unknown feature"),
                "the error should name the problem, but was: " + result.err());
    }

    @Test
    void acceptsTheFeatureFlagsOnAValidRequest(@TempDir final Path directory) throws Exception {
        var result = run(fixture(directory).toString(), "--disable", "uncertainty", "--enable", "sensitivity");

        assertTrue(result.succeeded(),
                "valid feature flags should not stop the analysis, but stderr was: " + result.err());
    }
}