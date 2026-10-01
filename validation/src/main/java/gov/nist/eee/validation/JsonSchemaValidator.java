package gov.nist.eee.validation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;

import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Path;
import java.util.Set;

public class JsonSchemaValidator {
    private final ObjectMapper objectMapper;
    private final JsonSchema schema;

    private final JsonSchemaFactory schemaFactory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V201909);

    public JsonSchemaValidator(final ObjectMapper objectMapper, final Path schemaPath) {
        this.objectMapper = objectMapper;
        this.schema = getJsonSchema(schemaPath);
    }

    public JsonSchemaValidator(final ObjectMapper objectMapper, final InputStream schemaStream) {
        this.objectMapper = objectMapper;
        this.schema = getJsonSchema(schemaStream);
    }

    /**
     * Reads a schema and prepares it for concurrent use.
     *
     * <p>{@link JsonSchema#getValidators()} builds its validator map lazily, on first validation, with no
     * synchronization. Two threads reaching a fresh schema at the same time would both build it, and because the field is
     * not volatile one thread could observe a partially constructed map. {@code initializeValidators} does that work on the
     * constructing thread instead, so a validator built once and shared is genuinely safe to use from many threads.
     *
     * <p>What remains shared is immutable: the compiled validators themselves, and per-call state, which the library keeps
     * in a thread-local. Note that {@code $ref} resolution is <em>not</em> thread-safe, so a schema using {@code $ref} must
     * still be pre-resolved before it is shared; the E3 request schemas contain none.
     */
    private JsonSchema getJsonSchema(InputStream schema) {
        var jsonSchema = schemaFactory.getSchema(schema);
        jsonSchema.initializeValidators();
        return jsonSchema;
    }

    private JsonSchema getJsonSchema(Path schemaPath) {
        return getJsonSchema(this.getClass().getResourceAsStream(schemaPath.toString()));
    }

    public Set<ValidationMessage> validate(JsonNode node) {
        return schema.validate(node);
    }

    public <T> T validate(String json, Class<T> clazz) {
        try {
            var jsonNode = objectMapper.readTree(json);
            var result = schema.validate(jsonNode);

            if (!result.isEmpty())
                throw new RuntimeException(result.toString());

            var obj = objectMapper.treeToValue(jsonNode, clazz);
            var testResult = runValidationTests(obj);

            if (!testResult) {
                throw new RuntimeException("Additional validation tests failed");
            }

            return obj;
        } catch (JsonProcessingException e) {
            throw new RuntimeException(e);
        }
    }

    private <T> boolean runValidationTests(T instance) {
        for (var method : instance.getClass().getMethods()) {
            if (method.getAnnotation(ValidationTest.class) == null | method.getReturnType() != Result.class)
                continue;

            try {
                var result = (Result) method.invoke(instance);

                if (!(result instanceof Result.Success))
                    return false;
            } catch (InvocationTargetException | IllegalAccessException e) {
                throw new RuntimeException(e);
            }
        }

        return true;
    }
}
