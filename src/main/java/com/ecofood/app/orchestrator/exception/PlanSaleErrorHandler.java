package com.ecofood.app.orchestrator.exception;

import com.ecofood.app.config.ApiErrors;
import com.ecofood.app.orchestrator.controller.PlanSaleOrchestratorController;
import java.util.Map;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice(assignableTypes = PlanSaleOrchestratorController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class PlanSaleErrorHandler {
  @ExceptionHandler(HttpMessageNotReadableException.class)
  public ResponseEntity<Map<String, String>> invalidPayload(HttpMessageNotReadableException ex) {
    return ApiErrors.of(ex);
  }
}
