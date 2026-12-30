package com.ecofood.app.customer.controller;

import com.ecofood.app.customer.config.CustomerSettings;
import com.ecofood.app.customer.security.CustomerReceiptTokens;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The customer-portal QR a distribution partner prints on its bill.
 *
 * <p>This was a POST that took the buyer's email, created the account, and
 * only then handed back the QR. Sales create the Customer themselves now —
 * BatchTransactionService does it for every invoice whose Sale Orchestrator
 * has createCustomer enabled and whose invoiceHolder carries an email — so
 * there is nothing left to send and nothing left to create here. What
 * remains is a read of a single deployment-wide URL, which is what a GET is
 * for: no body, no side effect, repeatable.
 */
@RestController
@RequiredArgsConstructor
public class ExternalCustomerController {
  private final CustomerSettings settings;
  private final CustomerReceiptTokens tokens;

  /** The shape the POST returned, minus the email it no longer receives. */
  public record Qr(String loginUrl, String qrPngBase64) {}

  /**
   * Deliberately unauthorized beyond SecurityConfig's blanket
   * anyRequest().authenticated() — exactly as the POST was. The payload is
   * the public portal address and a picture of it, identical for every
   * caller, so there is nothing here to scope to a Tenant.
   */
  @GetMapping("/api/v1/external/customer")
  public ResponseEntity<Qr> qr() {
    // No ?tenant= on purpose: the portal resolves one through
    // CustomerAuthController.defaultTenant().
    String loginUrl = settings.base() + "/customer";
    return CustomerController.noStore(new Qr(loginUrl, tokens.qr(loginUrl)));
  }
}
