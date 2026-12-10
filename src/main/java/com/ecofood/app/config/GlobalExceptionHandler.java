package com.ecofood.app.config;

import jakarta.validation.ConstraintViolationException;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

/**
 * Maps service-layer exceptions to proper HTTP status codes, in the same
 * {"message": "..."} shape InternalJwtAuthenticationEntryPoint/
 * InternalJwtRequestFilter already use for 401s.
 *
 * Without this, an uncaught exception falls through to Spring Boot's
 * default /error forward — which Spring Security's filter chain also
 * re-evaluates as a separate request, masking the real status with its own
 * 401/403 if "/error" isn't explicitly permitted (see SecurityConfig).
 * Handling exceptions here, inside the normal DispatcherServlet flow,
 * avoids that forward entirely — the response is written before Spring
 * Security's error-dispatch handling ever comes into play.
 *
 * Status mapping follows this codebase's existing convention (see all the
 * orElseThrow(...) call sites across the service layer): IllegalArgumentException
 * is used for "X not found"/invalid-input lookups, IllegalStateException for
 * a precondition/external-dependency failure (e.g. a Keycloak admin call
 * failing, or a role that must be created manually but isn't).
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

  @ExceptionHandler(IllegalArgumentException.class)
  public ResponseEntity<Map<String, String>> handleIllegalArgument(IllegalArgumentException ex) {
    // new ObjectId("...") on a malformed id: the client's input is wrong (400), and the driver's text is internal.
    if (ex.getMessage() != null && ex.getMessage().contains("hexString")) {
      return ApiErrors.badRequest("Invalid ID format.");
    }
    return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(ApiErrors.MESSAGE, ApiErrors.statusMessage(HttpStatus.NOT_FOUND)));
  }

  /**
   * Client input errors Spring raises before the controller runs (body validation, unreadable/mistyped JSON,
   * mistyped or missing query/path parameters): 400 with a message naming the field, see ApiErrors.
   */
  @ExceptionHandler({
    MethodArgumentNotValidException.class, HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
    MissingServletRequestParameterException.class, MissingServletRequestPartException.class,
    HandlerMethodValidationException.class, ConstraintViolationException.class
  })
  public ResponseEntity<Map<String, String>> handleInvalidInput(Exception ex) {
    return ApiErrors.of(ex);
  }

  @ExceptionHandler(IllegalStateException.class)
  public ResponseEntity<Map<String, String>> handleIllegalState(IllegalStateException ex) {
    return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(ApiErrors.MESSAGE, ex.getMessage()));
  }

  @ExceptionHandler(ForbiddenException.class)
  public ResponseEntity<Map<String, String>> handleForbidden(ForbiddenException ex) {
    return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(ApiErrors.MESSAGE, ApiErrors.statusMessage(HttpStatus.FORBIDDEN)));
  }

  @ExceptionHandler(BadRequestException.class)
  public ResponseEntity<Map<String, String>> handleBadRequest(BadRequestException ex) {
    return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of(ApiErrors.MESSAGE, ex.getMessage()));
  }

  @ExceptionHandler(Exception.class)
  public ResponseEntity<Map<String, String>> handleUnexpected(Exception ex) {
    // Every built-in Spring MVC exception (unmatched route, wrong HTTP
    // method, bad request param, validation failure, ...) implements
    // ErrorResponse and already carries its own correct status — deferring
    // to it here avoids this catch-all forcing those down to a wrong 500.
    if (ex instanceof ErrorResponse errorResponse) {
      String detail = errorResponse.getBody().getDetail();
      int status = errorResponse.getStatusCode().value();
      // 403/404 always answer one fixed sentence: the reason (role, scope, "X not found: id") is not disclosed, and a
      // missing resource looks the same as one in another Tenant. A ResponseStatusException without a reason has no
      // detail and a technical getMessage() ("404 NOT_FOUND").
      boolean fixed = status == 403 || status == 404 || detail == null || detail.isBlank();
      return ResponseEntity.status(errorResponse.getStatusCode())
          .body(Map.of(ApiErrors.MESSAGE, fixed ? ApiErrors.statusMessage(errorResponse.getStatusCode()) : detail));
    }
    log.error("Unhandled exception while processing request", ex);
    return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
        .body(Map.of(ApiErrors.MESSAGE, "An unexpected error occurred"));
  }
}
