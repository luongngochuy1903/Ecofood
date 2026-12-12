package com.ecofood.app.transaction.security;

import com.ecofood.app.config.ForbiddenException;
import com.ecofood.core.security.AuthenticationContext;
import org.springframework.stereotype.Service;

/**
 * Permission/claims checks for the transaction module's controllers —
 * moved out of TransactionController/BatchTransactionController verbatim
 * (same conditions, same messages) so the controllers only delegate.
 */
@Service
public class TransactionAccess {

  public record Actor(String tenant, String subject) {}

  /** Was TransactionController's private actor(permission) helper. */
  public Actor require(String permission) {
    var permissions = AuthenticationContext.getPermissions();
    if (permissions == null || !permissions.contains(permission))
      throw new ForbiddenException("Missing " + permission + " permission");
    var claims = AuthenticationContext.getClaims();
    String tenant = claims == null ? null : claims.get("tenantId", String.class),
        subject = claims == null ? null : claims.getSubject();
    if (tenant == null || tenant.isBlank() || subject == null || subject.isBlank())
      throw new ForbiddenException("Verified Tenant and subject required");
    return new Actor(tenant, subject);
  }

  public record BatchActor(String tenantId, String subject) {}

  /**
   * Was the inline permission check duplicated in both
   * BatchTransactionController#submit and #submitCsv — same exact
   * condition and message (note: unlike require() above, this does not
   * additionally check tenant/subject for blank, matching the original).
   */
  public BatchActor requireSubmitPermission() {
    var permissions = AuthenticationContext.getPermissions();
    var claims = AuthenticationContext.getClaims();
    if (permissions == null || !permissions.contains("transaction.create.party") || claims == null)
      throw new ForbiddenException("transaction.create.party required");
    return new BatchActor(claims.get("tenantId", String.class), claims.getSubject());
  }
}
