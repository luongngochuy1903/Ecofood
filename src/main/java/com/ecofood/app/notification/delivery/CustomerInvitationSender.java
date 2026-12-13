package com.ecofood.app.notification.delivery;

import com.ecofood.app.notification.entity.Notification;
import com.ecofood.app.notification.exception.DeliveryFailure;
import com.ecofood.core.client.CoreUserClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Delivers a Customer invitation: the login account is created here, and Keycloak writes and sends the email. */
@Service
@RequiredArgsConstructor
public class CustomerInvitationSender {
  private final CoreUserClient users;

  public void send(Notification notification) {
    try {
      users.provisionCustomerLogin(notification.getRecipientUserId());
    } catch (ResponseStatusException conflict) {
      // Retrying cannot help until someone resolves the account in Keycloak.
      boolean permanent = conflict.getStatusCode().value() == 409;
      throw new DeliveryFailure(permanent ? "LOGIN_EMAIL_CONFLICT" : "KEYCLOAK_SEND_FAILED", !permanent, false);
    } catch (RuntimeException unavailable) {
      throw new DeliveryFailure("KEYCLOAK_SEND_FAILED", true, false);
    }
  }
}
