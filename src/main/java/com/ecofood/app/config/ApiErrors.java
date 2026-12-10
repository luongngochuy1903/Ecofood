package com.ecofood.app.config;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import java.lang.reflect.Method;
import java.math.BigDecimal;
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
import org.springframework.validation.method.ParameterValidationResult;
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

  public static final String MESSAGE = "message";
  public static final String MALFORMED_JSON = "Request body is not valid JSON.";
  public static final String MISSING_BODY = "Request body is required.";
  public static final String INVALID_REQUEST = "Invalid request.";

  private static final String PARAMETER = "Parameter ";
  private static final String IS_REQUIRED = " is required.";
  private static final String NOT_BLANK = " must not be blank.";
  private static final String INVALID_TYPE = " has an invalid type.";
  private static final String UNSUPPORTED_VALUE = " has an unsupported value.";
  private static final String VALID_DATE_TIME = " must be a valid date-time.";
  private static final String POSITIVE = "Positive";
  private static final String POSITIVE_OR_ZERO = "PositiveOrZero";
  private static final String NEGATIVE = "Negative";
  private static final String NEGATIVE_OR_ZERO = "NegativeOrZero";

  public static ResponseEntity<Map<String, String>> badRequest(String message) {
    return ResponseEntity.badRequest().body(Map.of(MESSAGE, message));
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
    if (ex instanceof MissingServletRequestParameterException e) return PARAMETER + e.getParameterName() + IS_REQUIRED;
    if (ex instanceof MissingServletRequestPartException e) return PARAMETER + e.getRequestPartName() + IS_REQUIRED;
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
      case 400 -> INVALID_REQUEST;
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
    return rule(first.getField(), first.getCode(), first.getRejectedValue(), attributes(first));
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
      case "Min", "DecimalMin", "Max", "DecimalMax", POSITIVE, POSITIVE_OR_ZERO, NEGATIVE, NEGATIVE_OR_ZERO -> 2;
      case "Digits" -> 3;
      default -> 4;
    };
  }

  /** One sentence per constraint, naming the field. */
  static String rule(String field, String code, Object value, Map<String, Object> attributes) {
    boolean many = isMany(value);
    String c = code == null ? "" : code;
    return switch (c) {
      case "NotNull" -> field + IS_REQUIRED;
      case "NotBlank" -> value == null ? field + IS_REQUIRED : field + NOT_BLANK;
      case "NotEmpty" -> notEmpty(field, value, many);
      case "Size", "Length" -> size(field, value, many, attributes);
      case "Min", "DecimalMin", POSITIVE, POSITIVE_OR_ZERO -> field + " must be at least " + bound(attributes, lowerFallback(c)) + ".";
      case "Max", "DecimalMax", NEGATIVE, NEGATIVE_OR_ZERO -> field + " must be at most " + bound(attributes, upperFallback(c)) + ".";
      case "Pattern" -> field + " has an invalid format.";
      case "Email" -> field + " must be a valid email address.";
      case "Digits" -> digits(field, attributes);
      case "Past", "PastOrPresent", "Future", "FutureOrPresent" -> field + " is not an allowed date.";
      default -> field + " is invalid.";
    };
  }

  private static boolean isMany(Object value) {
    return value instanceof Collection<?> || value instanceof Map<?, ?> || (value != null && value.getClass().isArray());
  }

  private static String notEmpty(String field, Object value, boolean many) {
    if (value == null) return field + IS_REQUIRED;
    return many ? field + " must contain at least 1 item." : field + NOT_BLANK;
  }

  /** The bound of @Positive / @PositiveOrZero, which carry no "value" attribute. */
  private static String lowerFallback(String code) {
    if (POSITIVE.equals(code)) return "1";
    return POSITIVE_OR_ZERO.equals(code) ? "0" : null;
  }

  /** The bound of @Negative / @NegativeOrZero, which carry no "value" attribute. */
  private static String upperFallback(String code) {
    return code.startsWith(NEGATIVE) ? "0" : null;
  }

  private static String digits(String field, Map<String, Object> attributes) {
    int fraction = number(attributes.get("fraction"), 0);
    if (fraction == 0) return field + " must be a whole number.";
    return field + " must have at most " + number(attributes.get("integer"), 0) + " integer digits and " + fraction + " decimals.";
  }

  private static String size(String field, Object value, boolean many, Map<String, Object> attributes) {
    int min = number(attributes.get("min"), 0);
    int max = number(attributes.get("max"), Integer.MAX_VALUE);
    int length = length(value);
    boolean belowMin = length >= 0 && length < min;
    if (many) return belowMin ? field + " must contain at least " + min + " items." : field + " must contain at most " + max + " items.";
    if (length == 0 && min > 0) return field + NOT_BLANK;
    if (belowMin) return field + " must be at least " + min + " characters.";
    return field + " must be at most " + max + " characters.";
  }

  /** Length of a string / collection / map; -1 when the value is none of those. */
  private static int length(Object value) {
    if (value instanceof CharSequence s) return s.length();
    if (value instanceof Collection<?> col) return col.size();
    if (value instanceof Map<?, ?> map) return map.size();
    return -1;
  }

  private static String bound(Map<String, Object> attributes, String fallback) {
    Object v = attributes.get("value");
    if (v == null) return fallback == null ? "?" : fallback;
    try {
      return new BigDecimal(String.valueOf(v)).stripTrailingZeros().toPlainString(); // "0.00" → "0"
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
    if (String.valueOf(e.getMessage()).startsWith("Required request body is missing")) return MISSING_BODY;
    Throwable jackson = jacksonCause(e);
    if (jackson == null) return MALFORMED_JSON;
    String path = jsonPath(jackson);
    return path.isEmpty() ? MALFORMED_JSON : mappingProblem(jackson, path);
  }

  /** The first Jackson exception in the cause chain, or null. */
  private static Throwable jacksonCause(Throwable e) {
    for (Throwable t = e.getCause(); t != null; t = t.getCause() == t ? null : t.getCause()) {
      if (t.getClass().getName().contains("jackson")) return t;
    }
    return null;
  }

  /** What is wrong with the value at {@code path}, from the target type Jackson could not bind it to. */
  private static String mappingProblem(Throwable jackson, String path) {
    Class<?> target = invoke(jackson, "getTargetType") instanceof Class<?> c ? c : null;
    if (target == null) return path + INVALID_TYPE;
    // An enum given a string that is no constant has an unsupported value; given an object/array/number, the wrong type.
    if (target.isEnum()) return path + (invoke(jackson, "getValue") instanceof String ? UNSUPPORTED_VALUE : INVALID_TYPE);
    if (isDateTime(target)) return path + VALID_DATE_TIME;
    return path + INVALID_TYPE;
  }

  private static boolean isDateTime(Class<?> type) {
    return Temporal.class.isAssignableFrom(type) || Date.class.isAssignableFrom(type);
  }

  /** "a.b[0].c" from a Jackson mapping exception's path; "" for a parse error (no path). */
  private static String jsonPath(Throwable jackson) {
    if (!(invoke(jackson, "getPath") instanceof List<?> references)) return "";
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
    String name = PARAMETER + e.getName();
    Class<?> type = e.getRequiredType();
    if (type == null) return name + " has an invalid format.";
    if (type.isEnum()) return name + UNSUPPORTED_VALUE;
    if (isDateTime(type)) return name + VALID_DATE_TIME;
    boolean path = e.getParameter().hasParameterAnnotation(PathVariable.class);
    if (path && (Number.class.isAssignableFrom(type) || type.isPrimitive())) return name + " must be a number.";
    return name + " has an invalid format.";
  }

  /** The first broken constraint of the first invalid parameter. */
  private static String methodValidation(HandlerMethodValidationException e) {
    return e.getParameterValidationResults().stream()
        .flatMap(result -> result.getResolvableErrors().stream().limit(1).map(error -> parameterRule(result, error)))
        .findFirst()
        .orElse(INVALID_REQUEST);
  }

  private static String parameterRule(ParameterValidationResult result, MessageSourceResolvable error) {
    String[] codes = error.getCodes();
    String code = codes == null || codes.length == 0 ? "" : codes[codes.length - 1];
    return rule(result.getMethodParameter().getParameterName(), code, result.getArgument(), attributes(result, error));
  }

  private static Map<String, Object> attributes(ParameterValidationResult result, MessageSourceResolvable error) {
    try {
      return result.unwrap(error, ConstraintViolation.class).getConstraintDescriptor().getAttributes();
    } catch (IllegalArgumentException notAViolation) {
      return Map.of(); // not a bean-validation error
    }
  }

  private static String constraintViolations(ConstraintViolationException e) {
    return e.getConstraintViolations().stream().findFirst().map(v -> {
      String path = String.valueOf(v.getPropertyPath());
      String name = path.substring(path.lastIndexOf('.') + 1);
      String code = v.getConstraintDescriptor().getAnnotation().annotationType().getSimpleName();
      return rule(name, code, v.getInvalidValue(), v.getConstraintDescriptor().getAttributes());
    }).orElse(INVALID_REQUEST);
  }
}
