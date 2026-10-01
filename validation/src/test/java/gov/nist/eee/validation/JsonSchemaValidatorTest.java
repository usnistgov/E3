package gov.nist.eee.validation;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonSchemaValidatorTest {
    static ObjectMapper mapper;

    @BeforeAll
    static void setup() {
        mapper = JsonMapper.builder().build();
    }

    @Test
    void testValidObject() {
        JsonSchemaValidator validator = new JsonSchemaValidator(mapper, Path.of("/test-schema-1.json"));
        TestObject value = validator.validate("{\"property1\": 10}", TestObject.class);

        assertNotNull(value);
    }

    @Test
    void reportsSchemaErrorsForSyntacticallyValidJson() {
        var validator = new JsonSchemaValidator(mapper, Path.of("/test-schema-1.json"));
        var errors = validator.validate(mapper.readTree("{\"property1\": \"not an integer\"}"));

        assertEquals(1, errors.size());
        var error = errors.iterator().next();
        assertEquals("type", error.getKeyword());
        assertEquals("$.property1", error.getInstanceLocation().toString());
        assertEquals("$.property1: string found, integer expected", error.getMessage());
        assertEquals(error.getMessage(), error.toString());
        var exception = assertThrows(RuntimeException.class,
                () -> validator.validate("{\"property1\": \"not an integer\"}", TestObject.class));
        assertEquals("[$.property1: string found, integer expected]", exception.getMessage());
    }

    @Test
    void defaultsToDraft201909AndPreloadsLocalReferences() {
        var schema = """
                {
                  "$defs": {"number": {"type": "integer"}},
                  "type": "object",
                  "properties": {"property1": {"$ref": "#/$defs/number"}},
                  "unevaluatedProperties": false
                }
                """;
        var validator = new JsonSchemaValidator(mapper,
                new ByteArrayInputStream(schema.getBytes(StandardCharsets.UTF_8)));

        assertTrue(validator.validate(mapper.readTree("{\"property1\": 10}")).isEmpty());
        var errors = validator.validate(mapper.readTree("{\"property1\": 10, \"extra\": true}"));
        assertEquals(1, errors.size());
        assertEquals("unevaluatedProperties", errors.iterator().next().getKeyword());
    }

    @Test
    void testInvalidObject() {
        JsonSchemaValidator validator = new JsonSchemaValidator(mapper, Path.of("/test-schema-1.json"));
        assertThrows(RuntimeException.class, () -> validator.validate("\"property2\": \"Hello\"}", TestObject.class));
    }
}