package com.ecofood.app.notification;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.ecofood.app.notification.config.NotificationSettings;
import com.ecofood.app.notification.delivery.CustomerInvitationSender;
import com.ecofood.app.notification.entity.Notification;
import com.ecofood.app.notification.exception.DeliveryFailure;
import com.ecofood.app.notification.service.CustomerInvitations;
import com.ecofood.core.client.CoreUserClient;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class CustomerInvitationTest {
  private final MongoOperations session = mock(MongoOperations.class);
  private final CustomerInvitations invitations =
      new CustomerInvitations(new NotificationSettings("no-reply@example.org", true, 5, ""));
  private final CoreUserClient users = mock(CoreUserClient.class);

  @Test void queuesOneInvitationPerCustomerUnderTheSellingTenant() {
    invitations.queue(session, "seller", "c1", "A@Example.org");
    var captor = ArgumentCaptor.forClass(Notification.class);
    verify(session).insert(captor.capture());
    var notice = captor.getValue();
    assertEquals("seller", notice.getTenantId());
    assertEquals("c1", notice.getRecipientUserId());
    assertEquals("PENDING", notice.getStatus());
    when(session.findById(notice.getId(), Notification.class)).thenReturn(notice);
    invitations.queue(session, "other", "c1", "a@example.org");
    verify(session, times(1)).insert(any(Notification.class));
  }

  private DeliveryFailure failureWhen(RuntimeException cause) {
    doThrow(cause).when(users).provisionCustomerLogin("c1");
    var notice = new Notification();
    notice.setRecipientUserId("c1");
    return assertThrows(DeliveryFailure.class, () -> new CustomerInvitationSender(users).send(notice));
  }

  @Test void outageIsRetriedButAnAccountConflictIsNot() {
    assertTrue(failureWhen(new IllegalStateException("down")).retryable);
    assertFalse(failureWhen(new ResponseStatusException(HttpStatus.CONFLICT, "taken")).retryable);
  }
}
