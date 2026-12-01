package com.ecofood.app.transaction.controller;

import com.ecofood.app.config.Audited;
import com.ecofood.app.config.AuditInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import com.ecofood.core.enums.AuditAction;

import com.ecofood.app.config.BadRequestException;
import com.ecofood.app.transaction.csv.BatchTransactionCsvParser;
import com.ecofood.app.transaction.dto.BatchTransactionDtos;
import com.ecofood.app.transaction.security.TransactionAccess;
import com.ecofood.app.transaction.service.BatchTransactionService;
import jakarta.validation.Valid;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/sales/transactions")
public class BatchTransactionController {
  private final BatchTransactionService service;
  private final BatchTransactionCsvParser csvParser;
  private final TransactionAccess access;

  @Audited(AuditAction.CREATE)
  @PostMapping
  public BatchTransactionDtos.Response submit(@Valid @RequestBody BatchTransactionDtos.Request request,
      HttpServletRequest httpRequest) {
    var actor = access.requireSubmitPermission();
    var result = service.submit(actor.tenantId(), actor.subject(), request);
    if (result.transaction().invoices().stream().noneMatch(invoice -> "ACCEPTED".equals(invoice.result()))) {
      httpRequest.setAttribute(AuditInterceptor.BUSINESS_FAILURE, true);
    }
    return result;
  }

  /**
   * Same submit path as {@link #submit}, just sourced from a CSV upload
   * instead of a JSON body — BatchTransactionCsvParser builds the identical
   * Request shape, then this delegates to the exact same
   * BatchTransactionService.submit(), so every validation/persistence/
   * confirmation/metrics rule applies unchanged.
   */
  @Audited(AuditAction.CREATE)
  @PostMapping(path = "/csv", consumes = "multipart/form-data")
  public BatchTransactionDtos.Response submitCsv(@RequestParam("file") MultipartFile file,
      HttpServletRequest httpRequest) {
    var actor = access.requireSubmitPermission();
    if (file == null || file.isEmpty()) throw new BadRequestException("CSV file is required");
    BatchTransactionDtos.Request request;
    try {
      request = csvParser.parse(file.getInputStream());
    } catch (IOException failure) {
      throw new BadRequestException("Unable to read CSV file: " + failure.getMessage());
    }
    var result = service.submit(actor.tenantId(), actor.subject(), request);
    if (result.transaction().invoices().stream().noneMatch(invoice -> "ACCEPTED".equals(invoice.result()))) {
      httpRequest.setAttribute(AuditInterceptor.BUSINESS_FAILURE, true);
    }
    return result;
  }
}
