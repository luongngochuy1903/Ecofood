package com.ecofood.app.transaction.exception;

import com.ecofood.app.metrics.service.KpiProcessingException;
import com.ecofood.app.transaction.controller.BatchTransactionController;
import com.ecofood.app.transaction.controller.TransactionController;
import java.util.Map;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * Was three controller-local @ExceptionHandler methods split across
 * TransactionController and BatchTransactionController — moved here
 * verbatim (same exception types, same response bodies/status codes),
 * same HIGHEST_PRECEDENCE convention as the other per-module *ApiErrors
 * advices so it still wins over GlobalExceptionHandler's generic fallback.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = {TransactionController.class, BatchTransactionController.class})
public class TransactionApiErrors {

  private static final String MESSAGE = "message";

  @ExceptionHandler(HttpMessageNotReadableException.class)
  public ResponseEntity<Map<String, String>> invalidPayload(HttpMessageNotReadableException ex) {
    return ResponseEntity.badRequest().body(Map.of(MESSAGE, "Malformed transaction JSON"));
  }

  @ExceptionHandler(MethodArgumentTypeMismatchException.class)
  public ResponseEntity<Map<String, String>> invalidParameter(MethodArgumentTypeMismatchException ex) {
    return ResponseEntity.badRequest().body(Map.of(MESSAGE, "Invalid query parameter: " + ex.getName()));
  }

  @ExceptionHandler(KpiProcessingException.class)
  public ResponseEntity<Map<String, String>> unavailable(KpiProcessingException failure) {
    return ResponseEntity.status(503).body(Map.of("code", failure.code(),
        MESSAGE, "Batch not accepted: MongoDB transaction capability is unavailable"));
  }
}
