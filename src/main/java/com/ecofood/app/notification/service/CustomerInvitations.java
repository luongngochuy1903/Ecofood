package com.ecofood.app.notification.service;

import com.ecofood.app.notification.config.NotificationSettings;
import com.ecofood.app.notification.entity.Notification;
import com.ecofood.core.service.CustomerInvitationService;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.stereotype.Service;

/** Puts Customer invitations on the notification queue; NotificationDelivery sends and retries them. */
@Service
@RequiredArgsConstructor
public class CustomerInvitations implements CustomerInvitationService {
  private final NotificationSettings settings;

  @Override
  public void queue(MongoOperations session, String tenantId, String customerId, String email) {
    String id = customerId + ":" + NotificationRecipients.CUSTOMER_INVITATION;
    // One per Customer: a second sale before the first delivery must not invite again.
    if (session.findById(id, Notification.class) != null) return;
    var now = Instant.now();
    var notice = new Notification();
    notice.setId(id);
    notice.setTenantId(tenantId);
    notice.setRuleId("SYSTEM_CUSTOMER_INVITATION");
    notice.setType(NotificationRecipients.CUSTOMER_INVITATION);
    notice.setRecipientUserId(customerId);
    notice.setSendTo(NotificationSettings.canonical(email));
    notice.setSendFrom(settings.from);
    notice.setSubject("EcoFood: Customer account invitation");
    notice.setContent("Invitation to verify the email address and set a password for the customer account.");
    notice.setCreatedAt(now);
    notice.setNextAttemptAt(now);
    session.insert(notice);
  }
}
