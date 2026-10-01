package gov.nist.eee.cli;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.json.JsonMapper;
import gov.nist.eee.config.E3Settings;
import gov.nist.eee.config.Feature;
import gov.nist.eee.object.input.Input;
import gov.nist.eee.util.Result;
import gov.nist.eee.validation.InputParser;
import gov.nist.eee.validation.error.InvalidRequestException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Command(name = "e3", mixinStandardHelpOptions = true, version = "E3 alpha-2.0", description = "General use economic evaluation engine.")
public class E3Cli implements Runnable {
    private static final Logger logger = LoggerFactory.getLogger(E3Cli.class);

    @Parameters(index = "0", paramLabel = "INPUT", description = "JSON file with E3 options.")
    private File input;

    @Parameters(index = "1", arity = "0..1", paramLabel = "OUTPUT_OBJECTS",
            description = "Comma separated outputs to report, overriding the outputObjects in the request file.")
    private String outputObjects;

    @Option(names = {"-o", "--output"}, paramLabel = "FILE", description = "Output file path. Defaults to standard output.")
    private File output;

    @Option(names = "--enable", paramLabel = "FEATURE",
            description = "Enable a feature, overriding its environment variable. Repeatable. One of: uncertainty, "
                    + "sensitivity, edges.")
    private List<String> enable;

    @Option(names = "--disable", paramLabel = "FEATURE",
            description = "Disable a feature, overriding its environment variable. Repeatable. One of: uncertainty, "
                    + "sensitivity, edges.")
    private List<String> disable;

    private final JsonMapper mapper;

    public E3Cli() {
        // Mirrors the web application's Jackson configuration in application.properties, because both must produce the
        // same JSON for the same analysis.
        //
        // Unknown properties are ignored, matching the web API. The request schema requires "numberOfAlternatives", which
        // no record binds, so failing on unknown properties would reject every valid request.
        //
        // Visibility is ANY because the output records carry their values in private and protected fields with no accessors,
        // and the response keys are those field names.
        mapper = JsonMapper.builder()
                .configure(MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS, true)
                .configure(EnumFeature.READ_ENUMS_USING_TO_STRING, false)
                .configure(EnumFeature.WRITE_ENUMS_USING_TO_STRING, false)
                .configure(DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY, true)
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
                .configure(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, false)
                .configure(SerializationFeature.FAIL_ON_EMPTY_BEANS, false)
                .configure(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY, false)
                .changeDefaultVisibility(visibility -> visibility.withVisibility(PropertyAccessor.ALL,
                        JsonAutoDetect.Visibility.ANY))
                .build();
    }

    @Override
    public void run() {
        var settings = settings();
        logger.debug("Using settings {}", settings);

        Input input;

        try {
            input = parse(settings);
        } catch (InvalidRequestException | JacksonException e) {
            throw new CommandLine.ExecutionException(spec.commandLine(), e.getMessage(), e);
        }

        var results = new gov.nist.eee.E3(settings).analyze(input);

        try {
            write(results);
        } catch (IOException | JacksonException e) {
            logger.debug("Could not write the analysis result", e);
            throw new CommandLine.ExecutionException(spec.commandLine(), "Could not write the analysis result");
        }
    }

    /**
     * Reads, validates and binds the request.
     *
     * @throws InvalidRequestException When the request cannot be read at all, as opposed to failing validation.
     */
    private Input parse(final E3Settings settings) {
        var parser = new InputParser(mapper, settings);
        var payload = read();

        // A schema violation is a rejected request and reported as a value; only an unreadable one throws.
        var result = parser.parse(payload);

        if (result instanceof Result.Failure<Input, ?> failure)
            throw new CommandLine.ExecutionException(spec.commandLine(), "Request is not valid: " + failure.error());

        return applyOutputObjects(((Result.Success<Input, ?>) result).value());
    }

    /**
     * Applies the {@code outputObjects} parameter, when given, to an already bound request.
     */
    private Input applyOutputObjects(final Input input) {
        if (outputObjects == null) return input;

        if (input.analysis() == null)
            throw new CommandLine.ExecutionException(spec.commandLine(),
                    "Cannot override outputObjects because the request has no \"analysisObject\"");

        var requested = List.of(outputObjects.split("\\s*,\\s*"));
        logger.info("Overriding outputObjects with {}", requested);

        return new Input(input.analysis().withOutputObjects(requested), input.alternativeObjects(), input.bcnObjects(),
                input.extensions());
    }

    /**
     * Builds the settings from the environment with any {@code --enable} and {@code --disable} applied on top. The
     * environment itself is never modified.
     */
    private E3Settings settings() {
        var environment = new HashMap<>(System.getenv());

        // --enable wins over --disable, so a later flag is the one that takes effect.
        for (var feature : orEmpty(disable)) environment.put(variable(feature, "--disable"), "false");
        for (var feature : orEmpty(enable)) environment.put(variable(feature, "--enable"), "true");

        return E3Settings.from(environment);
    }

    private static List<String> orEmpty(final List<String> features) {
        return features == null ? List.of() : features;
    }

    /**
     * Resolves a feature name given on the command line to the environment variable that controls it. An unknown name is a
     * usage error rather than a setting that quietly does nothing.
     */
    private String variable(final String feature, final String option) {
        var match = Arrays.stream(Feature.values()).filter(candidate -> candidate.name().equalsIgnoreCase(feature));

        return match.findFirst()
                .map(Feature::variable)
                .orElseThrow(() -> new CommandLine.ParameterException(spec.commandLine(),
                        "Unknown feature \"" + feature + "\" given to " + option + ", expected one of " + featureNames()));
    }

    private static String featureNames() {
        return Arrays.stream(Feature.values()).map(Feature::name).map(name -> name.toLowerCase())
                .collect(Collectors.joining(", "));
    }

    private String read() {
        try {
            return Files.readString(input.toPath(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            // The cause is logged rather than attached, because picocli reports the cause of an execution exception in
            // place of the exception's own message, and "path/to/file" is not something a caller can act on.
            logger.debug("Could not read {}", input, e);
            throw new CommandLine.ExecutionException(spec.commandLine(), "Could not read " + input);
        }
    }

    private void write(final Map<String, Object> results) throws IOException {
        // A Result.Failure from a synchronous pipeline is dropped by E3 rather than reported, so an empty result means the
        // requested outputs produced nothing. Say so instead of printing an empty object.
        if (results.isEmpty())
            logger.warn("The analysis produced no output. Check that the requested outputs exist and that any feature "
                    + "providing them is enabled.");

        var json = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(results);

        if (output == null) {
            // Written through the command line rather than System.out, so redirection and tests see the result.
            var out = spec.commandLine().getOut();
            out.println(json);
            out.flush();
            return;
        }

        var parent = output.toPath().toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);

        Files.writeString(output.toPath(), json, StandardCharsets.UTF_8);
        logger.info("Wrote the analysis result to {}", output.toPath());
    }

    /**
     * Remembers the spec picocli parsed this command with, so failures raised from {@link #run()} can name it and picocli
     * reports them with the exit code and usage help a user expects.
     */
    @Spec
    private CommandLine.Model.CommandSpec spec;

    /**
     * Builds the command line, shared by {@link #main(String[])} and the tests so that both report failures the same way.
     *
     * <p>An expected failure, such as a missing file or a rejected request, is reported as its message alone. The stack
     * trace behind it describes this program rather than anything the caller can act on, and the response JSON goes to
     * standard output, so diagnostics are kept plain and on standard error.
     */
    public static CommandLine newCommandLine() {
        return new CommandLine(new E3Cli())
                // Colour is off outright rather than automatic. On a current JDK System.console() is non-null even when
                // output is redirected, so an automatic scheme writes escape codes into redirected logs.
                .setColorScheme(CommandLine.Help.defaultColorScheme(CommandLine.Help.Ansi.OFF))
                .setExecutionExceptionHandler((exception, commandLine, parseResult) -> {
                    var message = exception.getMessage() == null ? exception.getClass().getSimpleName()
                            : exception.getMessage();
                    var err = commandLine.getErr();
                    err.println(commandLine.getColorScheme().errorText(message));
                    err.flush();

                    return commandLine.getCommandSpec().exitCodeOnExecutionException();
                });
    }

    public static void main(String[] args) {
        System.exit(newCommandLine().execute(args));
    }
}
