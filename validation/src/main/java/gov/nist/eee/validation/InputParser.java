package gov.nist.eee.validation;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import gov.nist.eee.E3;
import gov.nist.eee.config.E3Settings;
import gov.nist.eee.object.InputExtensionRegistry;
import gov.nist.eee.object.input.Alternative;
import gov.nist.eee.object.input.Analysis;
import gov.nist.eee.object.input.Bcn;
import gov.nist.eee.object.input.Input;
import gov.nist.eee.tuple.Tuple2;
import gov.nist.eee.util.Result;
import gov.nist.eee.validation.error.InvalidRequestException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Validates an E3 request against its JSON schema and binds it to an {@link Input}.
 *
 * <p>This is the single place where a request's JSON shape is turned into an {@link Input}. The mapping is not a plain
 * {@code readValue} because the wire format and the records disagree in two places:
 *
 * <ul>
 * <li>the request names the analysis {@code analysisObject}, while the record component is {@code analysis};</li>
 * <li>the request may carry keys with no matching component, most notably {@code numberOfAlternatives}, which the schema
 * requires but no pipeline reads. Unknown keys are ignored rather than rejected.</li>
 * </ul>
 *
 * <p>Optional request parts are described by {@link InputExtensionRegistry} rather than being hardcoded, so a feature that is
 * disabled contributes neither a binding nor a schema and its key is reported as unknown.
 */
public class InputParser {
    private static final Logger logger = LoggerFactory.getLogger(InputParser.class);

    /**
     * A parser is immutable once constructed and its validators are safe to share across threads, so a caller serving
     * concurrent requests — such as the web API — should build one and keep it rather than build one per request.
     */
    private final ObjectMapper mapper;
    private final JsonSchemaValidator mainValidator;
    private final Map<String, Tuple2<JsonSchemaValidator, JavaType>> extensions;

    /**
     * Creates a parser that binds requests validated against the request schema shipped in core.
     *
     * @param mapper    The mapper used to read and bind the request. It must not fail on unknown properties, otherwise the
     *                  required-but-unbound {@code numberOfAlternatives} key rejects every valid request.
     * @param settings  The settings deciding which optional features are available.
     */
    public InputParser(final ObjectMapper mapper, final E3Settings settings) {
        this(mapper, new JsonSchemaValidator(mapper, E3.validationSchema()), extensions(mapper, settings));
    }

    /**
     * Creates a parser with a caller supplied main validator, for tests and for callers that already hold one.
     *
     * @param mapper        The mapper used to read and bind the request.
     * @param mainValidator The validator for the request as a whole.
     * @param extensions    The per-extension validators and target types, keyed by the property name a request uses.
     */
    public InputParser(final ObjectMapper mapper, final JsonSchemaValidator mainValidator,
                       final Map<String, Tuple2<JsonSchemaValidator, JavaType>> extensions) {
        this.mapper = mapper;
        this.mainValidator = mainValidator;
        this.extensions = Map.copyOf(extensions);
    }

    private static Map<String, Tuple2<JsonSchemaValidator, JavaType>> extensions(final ObjectMapper mapper,
                                                                                 final E3Settings settings) {
        var result = new HashMap<String, Tuple2<JsonSchemaValidator, JavaType>>();

        for (var spec : InputExtensionRegistry.specs(settings).entrySet()) {
            var type = extensionType(mapper, spec.getValue().type(), spec.getValue().container());
            result.put(spec.getKey(), new Tuple2<>(new JsonSchemaValidator(mapper, spec.getValue().schema().get()), type));
        }

        logger.debug("Extensions {}", result.keySet());

        return result;
    }

    private static JavaType extensionType(final ObjectMapper mapper, final Class<?> type, final Class<?> containerType) {
        if (containerType.equals(Void.class)) return mapper.getTypeFactory().constructType(type);

        return mapper.getTypeFactory().constructParametricType(containerType, type);
    }

    /**
     * Validates and binds a request.
     *
     * @param payload The request JSON.
     * @return The bound input, or the schema violations that stopped it.
     * @throws InvalidRequestException When the body cannot be read or bound at all, as opposed to failing validation.
     */
    public Result<Input, Set<ValidationError>> parse(final String payload) {
        JsonNode node;

        try {
            node = mapper.readTree(payload);
        } catch (JacksonException e) {
            throw new InvalidRequestException("Request body could not be parsed as JSON", e);
        }

        if (node == null || node.isMissingNode())
            throw new InvalidRequestException("Request body could not be parsed as JSON");

        var mainResult = mainValidator.validate(node);
        if (!mainResult.isEmpty()) return new Result.Failure<>(mainResult);

        return parseExtensions(node).map(this::bind);
    }

    /**
     * Applies the schema of every known extension to the request property carrying it.
     */
    private Result<Map<String, JsonNode>, Set<ValidationError>> parseExtensions(final JsonNode node) {
        Map<String, JsonNode> properties;

        try {
            var type = mapper.getTypeFactory().constructMapType(HashMap.class, String.class, JsonNode.class);
            properties = mapper.treeToValue(node, type);
        } catch (JacksonException e) {
            throw new InvalidRequestException("Request body could not be read as an object", e);
        }

        for (var entry : properties.entrySet()) {
            var extension = extensions.get(entry.getKey());
            if (extension == null) continue;

            var result = extension.e1().validate(entry.getValue());
            if (!result.isEmpty()) return new Result.Failure<>(result);
        }

        return new Result.Success<>(properties);
    }

    /**
     * Binds the three known request parts and every known extension. Validation has already established that the three
     * required parts are present, so a missing one here means the schema and this method disagree.
     */
    private Input bind(final Map<String, JsonNode> properties) {
        var analysisNode = properties.get("analysisObject");
        var alternativeNode = properties.get("alternativeObjects");
        var bcnNode = properties.get("bcnObjects");

        if (analysisNode == null || alternativeNode == null || bcnNode == null)
            throw new InvalidRequestException(
                    "Request is missing one of the required properties \"analysisObject\", \"alternativeObjects\" or \"bcnObjects\"");

        try {
            var alternativeType = mapper.getTypeFactory().constructCollectionLikeType(ArrayList.class, Alternative.class);
            var bcnType = mapper.getTypeFactory().constructCollectionLikeType(ArrayList.class, Bcn.class);

            var analysis = mapper.treeToValue(analysisNode, Analysis.class);
            List<Alternative> alternatives = mapper.treeToValue(alternativeNode, alternativeType);
            List<Bcn> bcns = mapper.treeToValue(bcnNode, bcnType);

            var bound = new HashMap<String, Object>();

            for (var entry : properties.entrySet()) {
                var property = entry.getKey();

                if (property.equals("analysisObject")
                        || property.equals("alternativeObjects")
                        || property.equals("bcnObjects"))
                    continue;

                var extension = extensions.get(property);
                if (extension == null) {
                    logger.warn("Property: \"{}\" does not have a validator, ignoring.", property);
                    continue;
                }

                bound.put(property, mapper.treeToValue(entry.getValue(), extension.e2()));
            }

            return new Input(analysis, alternatives, bcns, bound);
        } catch (JacksonException e) {
            throw new InvalidRequestException("Request body could not be mapped to an E3 input object", e);
        }
    }
}
