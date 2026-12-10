package com.ecofood.app.config;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import java.lang.reflect.Method;
import java.time.temporal.Temporal;
import java.util.Collection;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

/**
 * One place that turns "the client sent something wrong" into a 400 whose message says what is wrong and names the
 * field, in the {"message": "..."} shape of every other error. Used by GlobalExceptionHandler and by the per-module
 * *ApiErrors advices (which used to answer a fixed "Invalid ... request" for every input error).
 *
 * <p>One English sentence per rule (the cases of EcoFood-Auto tests/contract/CASES.md), always naming the field (dot
 * path, e.g. contact.contactPartyName) or parameter, so a client can show or translate it per field.
 */
public final class ApiErrors {
  private ApiErrors() {}

  public static final String MALFORMED_JSON = "Request body is not valid JSON.";
  public static final String MISSING_BODY = "Request body is required.";

  public static ResponseEntity<Map<String, String>> badRequest(String message) {
    return ResponseEntity.badRequest().body(Map.of("message", message));
  }

  /** The 400 for any Spring MVC input error; null when the exception is not one (caller decides). */
  public static ResponseEntity<Map<String, String>> of(Exception ex) {
    String message = messageOf(ex);
    return message == null ? null : badRequest(message);
  }

  public static String messageOf(Exception ex) {
    if (ex instanceof MethodArgumentNotValidException e) return bodyValidation(e);
    if (ex instanceof HttpMessageNotReadableException e) return unreadable(e);
    if (ex instanceof MethodArgumentTypeMismatchException e) return typeMismatch(e);
    if (ex instanceof MissingServletRequestParameterException e) return "Parameter " + e.getParameterName() + " is required.";
    if (ex instanceof MissingServletRequestPartException e) return "Parameter " + e.getRequestPartName() + " is required.";
    if (ex instanceof HandlerMethodValidationException e) return methodValidation(e);
    if (ex instanceof ConstraintViolationException e) return constraintViolations(e);
    return null;
  }

  /** The message for an out-of-range page/size, or null when both are valid. */
  public static String pagination(int page, int size, int maxPage, int maxSize) {
    if (page < 0) return "page must be at least 0.";
    if (page > maxPage) return "page must be at most " + maxPage + ".";
    if (size < 1) return "size must be at least 1.";
    if (size > maxSize) return "size must be at most " + maxSize + ".";
    return null;
  }

  /** Human message for a status whose exception carried no text (e.g. ResponseStatusException(NOT_FOUND)). */
  public static String statusMessage(HttpStatusCode status) {
    return switch (status.value()) {
      case 400 -> "Invalid request.";
      case 401 -> "Authentication is required.";
      case 403 -> "You do not have permission to perform this action.";
      case 404 -> "Resource not found.";
      case 405 -> "HTTP method not supported for this path.";
      case 409 -> "The resource has changed; reload and try again.";
      case 415 -> "Content type not supported.";
      default -> "The request could not be processed.";
    };
  }

  // ---------------------------------------------------------------- request body: bean validation

  private static String bodyValidation(MethodArgumentNotValidException e) {
    List<FieldError> errors = e.getBindingResult().getFieldErrors();
    if (errors.isEmpty()) {
      var global = e.getBindingResult().getGlobalError();
      return global != null && global.getDefaultMessage() != null ? global.getDefaultMessage() : MISSING_BODY;
    }
    // Deterministic: the first field in path order; on that field the most basic broken rule (required before
    // length before format), so "  " reports "must not be blank" rather than "not a valid email".
    FieldError first = errors.stream()
        .min(Comparator.comparing(FieldError::getField).thenComparing(error -> priority(error.getCode()))).orElseThrow();
    Map<String, Object> attributes = attributes(first);
    return rule(first.getField(), first.getCode(), first.getRejectedValue(), attributes);
  }

  private static Map<String, Object> attributes(FieldError error) {
    try {
      ConstraintViolation<?> violation = error.unwrap(ConstraintViolation.class);
      return violation.getConstraintDescriptor().getAttributes();
    } catch (IllegalArgumentException notAViolation) {
      return Map.of();
    }
  }

  private static int priority(String code) {
    return switch (code == null ? "" : code) {
      case "NotNull", "NotBlank", "NotEmpty" -> 0;
      case "Size", "Length" -> 1;
      case "Min", "DecimalMin", "Max", "DecimalMax", "Positive", "PositiveOrZero", "Negative", "NegativeOrZero" -> 2;
      case "Digits" -> 3;
      default -> 4;
    };
  }

  /** One sentence per constraint, naming the field. */
  static String rule(String field, String code, Object value, Map<String, Object> attributes) {
    boolean many = value instanceof Collection<?> || value instanceof Map<?, ?> || (value != null && value.getClass().isArray());
    String c = code == null ? "" : code;
    return switch (c) {
      case "NotNull" -> field + " is required.";
      case "NotBlank" -> value == null ? field + " is required." : field + " must not be blank.";
      case "NotEmpty" -> value == null ? field + " is required."
          : many ? field + " must contain at least 1 item." : field + " must not be blank.";
      case "Size", "Length" -> size(field, value, many, attributes);
      case "Min", "DecimalMin", "Positive", "PositiveOrZero" ->
          field + " must be at least " + bound(attributes, c.startsWith("Positive") ? (c.equals("Positive") ? "1" : "0") : null) + ".";
      case "Max", "DecimalMax", "Negative", "NegativeOrZero" -> field + " must be at most " + bound(attributes, c.startsWith("Negative") ? "0" : null) + ".";
      case "Pattern" -> field + " has an invalid format.";
      case "Email" -> field + " must be a valid email address.";
      case "Digits" -> number(attributes.get("fraction"), 0) == 0 ? field + " must be a whole number."
          : field + " must have at most " + number(attributes.get("integer"), 0) + " integer digits and "
            + number(attributes.get("fraction"), 0) + " decimals.";
      case "Past", "PastOrPresent", "Future", "FutureOrPresent" -> field + " is not an allowed date.";
      default -> field + " is invalid.";
    };
  }

  private static String size(String field, Object value, boolean many, Map<String, Object> attributes) {
    int min = number(attributes.get("min"), 0);
    int max = number(attributes.get("max"), Integer.MAX_VALUE);
    int length = value instanceof CharSequence s ? s.length()
        : value instanceof Collection<?> col ? col.size() : value instanceof Map<?, ?> map ? map.size() : -1;
    if (many) return length >= 0 && length < min
        ? field + " must contain at least " + min + " items." : field + " must contain at most " + max + " items.";
    if (length == 0 && min > 0) return field + " must not be blank.";
    if (length >= 0 && length < min) return field + " must be at least " + min + " characters.";
    return field + " must be at most " + max + " characters.";
  }

  private static String bound(Map<String, Object> attributes, String fallback) {
    Object v = attributes.get("value");
    if (v == null) return fallback == null ? "?" : fallback;
    try {
      return new java.math.BigDecimal(String.valueOf(v)).stripTrailingZeros().toPlainString(); // "0.00" → "0"
    } catch (NumberFormatException notANumber) {
      return String.valueOf(v);
    }
  }

  private static int number(Object v, int fallback) {
    return v instanceof Number n ? n.intValue() : fallback;
  }

  // ---------------------------------------------------------------- request body: JSON that cannot be read

  /**
   * Broken JSON → MALFORMED_JSON; a value of the wrong type / unknown enum constant → names the field (from the
   * Jackson mapping path). Read reflectively so it works for Jackson 2 (com.fasterxml) and 3 (tools.jackson).
   */
  private static String unreadable(HttpMessageNotReadableException e) {
    String text = String.valueOf(e.getMessage());
    if (text.startsWith("Required request body is missing")) return MISSING_BODY;
    for (Throwable t = e.getCause(); t != null; t = t.getCause() == t ? null : t.getCause()) {
      String path = jsonPath(t);
      if (path == null) continue;
      if (path.isEmpty()) return MALFORMED_JSON;
      Class<?> target = invoke(t, "getTargetType") instanceof Class<?> c ? c : null;
      // An enum given a string that is no constant has an unsupported value; given an object/array/number, the wrong type.
      if (target != null && target.isEnum())
        return invoke(t, "getValue") instanceof String ? path + " has an unsupported value." : path + " has an invalid type.";
      if (target != null && (Temporal.class.isAssignableFrom(target) || Date.class.isAssignableFrom(target)))
        return path + " must be a valid date-time.";
      return path + " has an invalid type.";
    }
    return MALFORMED_JSON;
  }

  /** "a.b[0].c" from a Jackson mapping exception's path; "" for a parse error; null if t is not a Jackson error. */
  private static String jsonPath(Throwable t) {
    if (!t.getClass().getName().contains("jackson")) return null;
    if (!(invoke(t, "getPath") instanceof List<?> references)) return "";
    StringBuilder path = new StringBuilder();
    for (Object reference : references) {
      Object name = invoke(reference, "getPropertyName");
      if (name == null) name = invoke(reference, "getFieldName");
      Object index = invoke(reference, "getIndex");
      if (name != null) path.append(path.isEmpty() ? "" : ".").append(name);
      else if (index instanceof Integer i && i >= 0) path.append('[').append(i).append(']');
    }
    return path.toString();
  }

  private static Object invoke(Object target, String method) {
    try {
      Method m = target.getClass().getMethod(method);
      return m.invoke(target);
    } catch (ReflectiveOperationException | RuntimeException none) {
      return null;
    }
  }

  // ---------------------------------------------------------------- query / path parameters

  private static String typeMismatch(MethodArgumentTypeMismatchException e) {
    String name = e.getName();
    Class<?> type = e.getRequiredType();
    boolean path = e.getParameter().hasParameterAnnotation(PathVariable.class);
    if (type != null && type.isEnum()) return "Parameter " + name + " has an unsupported value.";
    if (type != null && (Temporal.class.isAssignableFrom(type) || Date.class.isAssignableFrom(type)))
      return "Parameter " + name + " must be a valid date-time.";
    if (path && type != null && (Number.class.isAssignableFrom(type) || type.isPrimitive())) return "Parameter " + name + " must be a number.";
    return "Parameter " + name + " has an invalid format.";
  }

  private static String methodValidation(HandlerMethodValidationException e) {
    for (var result : e.getParameterValidationResults()) {
      String name = result.getMethodParameter().getParameterName();
      for (MessageSourceResolvable error : result.getResolvableErrors()) {
        String[] codes = error.getCodes();
        String code = codes == null || codes.length == 0 ? "" : codes[codes.length - 1];
        Map<String, Object> attributes = Map.of();
        try {
          attributes = result.unwrap(error, ConstraintViolation.class).getConstraintDescriptor().getAttributes();
        } catch (IllegalArgumentException ignored) {
          // not a bean-validation error
        }
        return rule(name, code, result.getArgument(), attributes);
      }
    }
    return "Invalid request.";
  }

  private static String constraintViolations(ConstraintViolationException e) {
    return e.getConstraintViolations().stream().findFirst().map(v -> {
      String path = String.valueOf(v.getPropertyPath());
      String name = path.substring(path.lastIndexOf('.') + 1);
      String code = v.getConstraintDescriptor().getAnnotation().annotationType().getSimpleName();
      return rule(name, code, v.getInvalidValue(), v.getConstraintDescriptor().getAttributes());
    }).orElse("Invalid request.");
  }
}
