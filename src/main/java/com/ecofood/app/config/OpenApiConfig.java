package com.ecofood.app.config;

import com.fasterxml.jackson.annotation.JsonFormat;
import io.swagger.v3.oas.models.media.Schema;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.customizers.PropertyCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Makes the generated OpenAPI document match the JSON the API really sends. */
@Configuration
public class OpenApiConfig {

  /** springdoc ignores {@code @JsonFormat(shape = STRING)}: those decimals are strings on the wire. */
  @Bean
  public PropertyCustomizer decimalsSentAsStrings() {
    return (property, type) -> {
      boolean sentAsString =
          type.getCtxAnnotations() != null
              && Arrays.stream(type.getCtxAnnotations())
                  .anyMatch(a -> a instanceof JsonFormat format && format.shape() == JsonFormat.Shape.STRING);
      if (sentAsString && isNumber(property)) {
        property.setType("string");
        property.setTypes(Set.of("string"));
        property.setFormat("decimal");
      }
      return property;
    };
  }

  /** Fields left out of the response when null ({@code @JsonInclude(NON_NULL)}). */
  @Bean
  public OpenApiCustomizer fieldsOmittedWhenNull() {
    return openApi -> {
      Schema<?> metrics = openApi.getComponents().getSchemas().get("EconomicMetricsRequest");
      if (metrics != null) {
        metrics.addExtension("x-optional", List.of("tenantId", "currency"));
      }
    };
  }

  private static boolean isNumber(Schema<?> property) {
    return "number".equals(property.getType())
        || (property.getTypes() != null && property.getTypes().contains("number"));
  }
}
