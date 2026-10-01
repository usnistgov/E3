package gov.nist.eee.web;

import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.JacksonModule;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.module.SimpleModule;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.math.BigDecimal;

/**
 * Custom serializer for ensuring double values are outputted in expanded form and not shortened with e notation.
 */
@Configuration
public class ExpandedDoubleSerializerConfig {
    public static class ExpandedDoubleSerializer extends ValueSerializer<Double> {
        @Override
        public void serialize(Double value, JsonGenerator gen, SerializationContext serializers) {
            if(value.isNaN() || value.isInfinite())
                gen.writeNumber(value);
            else
                gen.writeNumber(BigDecimal.valueOf(value).toPlainString());
        }
    }

    @Bean
    public JacksonModule expandedDoubleModule() {
        var serializer = new ExpandedDoubleSerializer();
        var module = new SimpleModule();

        module.addSerializer(double.class, serializer);
        module.addSerializer(Double.class, serializer);

        return module;
    }
}
