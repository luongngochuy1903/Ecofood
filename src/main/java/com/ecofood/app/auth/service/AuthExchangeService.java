package com.ecofood.app.auth.service;

import com.ecofood.app.auth.service.InternalTokenService.TokenPair;
import com.ecofood.app.customer.security.CustomerIdentity;
import com.ecofood.app.customer.security.CustomerIdentity.ExchangeIdentity;
import com.nimbusds.jwt.JWTClaimsSet;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * Resolves an already-verified Keycloak token into this app's own identity
 * and mints a token pair — was inlined in AuthController#exchange (same
 * email-claim check, same customer-vs-regular-user branch, same realm
 * resolution, moved verbatim); the controller only logs/maps the outcome
 * to a 401 now, same as it already did for every other failure here.
 */
@Service
@RequiredArgsConstructor
public class AuthExchangeService {

  private final InternalTokenService internalTokenService;
  private final CustomerIdentity customerIdentity;

  public record ExchangeResult(TokenPair tokenPair, Map<String, Object> keycloakClaims) {}

  public ExchangeResult exchange(JWTClaimsSet keycloakClaims) {
    Object emailClaim = keycloakClaims.getClaims().get("email");
    String email = emailClaim != null ? emailClaim.toString() : null;
    if (email == null || email.isBlank()) {
      throw new IllegalArgumentException("Keycloak token has no email claim");
    }

    ExchangeIdentity customer = customerIdentity.guardExchange(keycloakClaims);

    // Resolve the tenant from the realm that actually issued this Keycloak
    // token — NOT the user's "primary" tenant assignment — so a user
    // assigned to multiple tenants gets a JWT scoped to the one they
    // actually logged into.
    String realm = KeycloakTokenVerifier.extractRealm(keycloakClaims.getIssuer());

    TokenPair tokenPair = customer == null
        ? internalTokenService.mintTokenPairForKeycloakLogin(email, realm)
        : internalTokenService.mintTokenPair(customer.userId(), customer.tenantId());

    return new ExchangeResult(tokenPair, keycloakClaims.getClaims());
  }
}
