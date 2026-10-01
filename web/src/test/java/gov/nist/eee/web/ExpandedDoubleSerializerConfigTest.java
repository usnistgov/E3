package gov.nist.eee.web;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = {JacksonAutoConfiguration.class, ExpandedDoubleSerializerConfig.class},
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ExpandedDoubleSerializerConfigTest {
    @Autowired
    JsonMapper mapper;

    record Doubles(double primitive, Double boxed) {}
    record Defaults(Kind kind, List<Integer> values, Optional<String> optional, LocalDateTime timestamp) {}
    enum Kind { VALUE }
    static class Hidden {
        private int value = 7;
    }
    static class Empty {}

    @Test
    void primitiveAndBoxedDoublesUseExpandedNotation() {
        assertEquals("{\"primitive\":" + java.math.BigDecimal.valueOf(1e20).toPlainString()
                        + ",\"boxed\":" + java.math.BigDecimal.valueOf(1e-7).toPlainString() + "}",
                mapper.writeValueAsString(new Doubles(1e20, 1e-7)));
    }

    @Test
    void finiteExtremesRemainNumbersWithoutExponents() {
        for (double value : new double[]{Double.MIN_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -0.0, 0.0}) {
            var json = mapper.writeValueAsString(new Doubles(value, value));
            assertFalse(json.matches(".*[0-9][eE][+-]?[0-9].*"));
            var tree = mapper.readTree(json);
            assertTrue(tree.get("primitive").isNumber());
            assertEquals(value == 0.0 ? 0.0 : value, tree.get("boxed").doubleValue());
        }
    }

    @Test
    void nonFiniteValuesRetainQuotedJacksonContract() {
        for (double value : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            var tree = mapper.readTree(mapper.writeValueAsString(new Doubles(value, value)));
            assertTrue(tree.get("primitive").isString());
            assertEquals(Double.toString(value), tree.get("boxed").asString());
        }
    }

    @Test
    void nullBoxedDoubleRemainsNull() {
        assertTrue(mapper.readTree(mapper.writeValueAsString(new Doubles(1.5, null))).get("boxed").isNull());
    }

    @Test
    void bindingDefaultsAndBuiltInJavaTypesArePreserved() {
        var value = mapper.readValue("{\"kind\":\"value\",\"values\":3,\"optional\":\"present\","
                + "\"timestamp\":\"2026-01-02T03:04:05\",\"numberOfAlternatives\":1}", Defaults.class);
        assertEquals(Kind.VALUE, value.kind());
        assertEquals(List.of(3), value.values());
        assertEquals(Optional.of("present"), value.optional());
        assertEquals(LocalDateTime.of(2026, 1, 2, 3, 4, 5), value.timestamp());
        var tree = mapper.readTree(mapper.writeValueAsString(value));
        assertEquals("2026-01-02T03:04:05", tree.get("timestamp").asString());
        assertEquals("present", tree.get("optional").asString());
    }

    @Test
    void explicitNullPrimitiveDefaultsToZeroWhileBoxedValueRemainsNull() {
        var value = mapper.readValue("{\"primitive\":null,\"boxed\":null}", Doubles.class);
        assertEquals(0.0, value.primitive());
        assertNull(value.boxed());
    }

    @Test
    void unknownEnumFailsRatherThanBindingToNull() {
        assertThrows(JacksonException.class,
                () -> mapper.readValue("{\"kind\":\"UNKNOWN\"}", Defaults.class));
    }

    @Test
    void privateFieldsAndEmptyBeansKeepTheirWireShape() {
        assertEquals("{\"value\":7}", mapper.writeValueAsString(new Hidden()));
        assertEquals("{}", mapper.writeValueAsString(new Empty()));
    }

    @Test
    void malformedJsonThrowsUncheckedJacksonException() {
        assertThrows(JacksonException.class, () -> mapper.readTree("{"));
        assertTrue(RuntimeException.class.isAssignableFrom(JacksonException.class));
    }
}
