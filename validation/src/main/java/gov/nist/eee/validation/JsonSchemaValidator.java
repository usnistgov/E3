package gov.nist.eee.validation;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import com.networknt.schema.path.PathType;

import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;

public class JsonSchemaValidator {
    private final ObjectMapper objectMapper;
    private final Schema schema;

    private final SchemaRegistry schemaRegistry = SchemaRegistry.withDefaultDialect(
            SpecificationVersion.DRAFT_2019_09,
            builder -> builder.schemaRegistryConfig(SchemaRegistryConfig.builder()
                    .pathType(PathType.LEGACY).preloadSchema(true).build()));

    public JsonSchemaValidator(final ObjectMapper objectMapper, final Path schemaPath) {
        this.objectMapper = objectMapper;
        this.schema = getJsonSchema(schemaPath);
    }

    public JsonSchemaValidator(final ObjectMapper objectMapper, final InputStream schemaStream) {
        this.objectMapper = objectMapper;
        this.schema = getJsonSchema(schemaStream);
    }

    private Schema getJsonSchema(InputStream schema) {
        return schemaRegistry.getSchema(schema);
    }

    private Schema getJsonSchema(Path schemaPath) {
        return getJsonSchema(this.getClass().getResourceAsStream(schemaPath.toString()));
    }

    public Set<ValidationError> validate(JsonNode node) {
        var errors = new LinkedHashSet<ValidationError>();
        schema.validate(node).forEach(error -> errors.add(new ValidationError(error)));
        return errors;
    }

    public <T> T validate(String json, Class<T> clazz) {
        try {
            var jsonNode = objectMapper.readTree(json);
            var result = validate(jsonNode);

            if (!result.isEmpty())
                throw new RuntimeException(result.toString());

            var obj = objectMapper.treeToValue(jsonNode, clazz);
            var testResult = runValidationTests(obj);

            if (!testResult) {
                throw new RuntimeException("Additional validation tests failed");
            }

            return obj;
        } catch (JacksonException e) {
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
