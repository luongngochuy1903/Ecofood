package com.ecofood.app.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import java.util.regex.Pattern;
import org.bson.types.ObjectId;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * A malformed ID in the URL is the client's mistake, not a missing resource: answer 400 "{name} is not a valid ID."
 * before any lookup, instead of the 404 "... not found" (or the driver's "hexString" text) a lookup would produce.
 * That way a client can tell "wrong ID" from "deleted / not yours".
 *
 * <p>Applies to path variables named {@code id} or ending in {@code Id}. An ID is either a Mongo ObjectId (24 hex) or a
 * SHA-256 hex digest (64 chars: complaints and their events, catalog publications, ...). Notifications use composite
 * string IDs and are not checked.
 */
@Configuration
public class PathIdValidation implements WebMvcConfigurer {
  private static final Pattern SHA256_HEX = Pattern.compile("^[0-9a-fA-F]{64}$");

  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    registry.addInterceptor(new HandlerInterceptor() {
      @Override
      public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) instanceof Map<?, ?> variables)) {
          return true;
        }
        String uri = request.getRequestURI();
        if (uri.startsWith("/api/v1/notifications/") && !uri.startsWith("/api/v1/notifications/rules/")) {
          return true;
        }
        for (var entry : variables.entrySet()) {
          String name = String.valueOf(entry.getKey());
          if (!name.equals("id") && !name.endsWith("Id")) continue;
          String value = String.valueOf(entry.getValue());
          boolean valid = ObjectId.isValid(value) || SHA256_HEX.matcher(value).matches();
          if (!valid) throw new BadRequestException(name + " is not a valid ID.");
        }
        return true;
      }
    }).addPathPatterns("/api/**");
  }
}
