package com.ecofood.app.transaction.controller;

import com.ecofood.app.config.Audited;
import com.ecofood.core.enums.AuditAction;

import com.ecofood.app.transaction.entity.Invoice;
import com.ecofood.app.transaction.security.TransactionAccess;
import com.ecofood.app.transaction.service.TransactionService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1")
public class TransactionController {
  private final TransactionService service;
  private final TransactionAccess access;

  @GetMapping("/transactions")
  public Page<Invoice> list(
      @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
    return service.list(access.require("transaction.read.party").tenant(), page, size);
  }

  @GetMapping("/transactions/{id}")
  public Invoice detail(@PathVariable String id) {
    return service.detail(access.require("transaction.read.party").tenant(), id);
  }
}
