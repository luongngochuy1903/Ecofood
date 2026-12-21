package com.ecofood.app.notification.service;

import com.ecofood.app.notification.config.NotificationSettings;
import com.ecofood.app.notification.entity.Notification;
import com.ecofood.app.notification.integration.NotificationAudience;
import com.ecofood.app.notification.integration.NotificationDirectory;
import com.ecofood.app.userACL.entity.UserEntity;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class NotificationRecipients {
  public static final String CUSTOMER_INVITATION = "CUSTOMER_INVITATION";
  private final NotificationDirectory directory;
  private List<NotificationAudience> audiences = List.of();
  @org.springframework.beans.factory.annotation.Autowired
  public void setAudiences(List<NotificationAudience> values) { audiences = List.copyOf(values); }
  public List<Recipient> resolve(com.ecofood.app.submission.entity.Submission event) {
    return audiences.stream().filter(a -> a.supports(event.event())).findFirst().map(a -> a.resolve(event))
        .orElseGet(List::of);
  }
  public record Recipient(String email, String userId) {}
  public boolean stillAllowed(Notification notification) {
    if (SaleConfirmationHandoff.TYPE.equals(notification.getType())) {
      var source=directory.sourceBatch(notification);
      var user=directory.user(notification.getRecipientUserId(),notification.getTenantId());
      return source!=null && !source.invoiceIds().isEmpty()
          && Objects.equals(source.submittedBy(),notification.getRecipientUserId())
          && user!=null && user.getUserCategory()!=null && "PARTNER".equals(user.getUserCategory().getUserCategoryCode())
          && NotificationSettings.validEmail(user.getEmail()) && NotificationSettings.canonical(user.getEmail()).equals(notification.getSendTo());
    }
    if (CUSTOMER_INVITATION.equals(notification.getType())) {
      var user = directory.customer(notification.getRecipientUserId());
      return user != null && NotificationSettings.validEmail(user.getEmail())
          && NotificationSettings.canonical(user.getEmail()).equals(notification.getSendTo());
    }
    return audiences.stream().filter(audience -> audience.supports(notification.getType())).findFirst()
        .map(audience -> audience.stillAllowed(notification)).orElse(false);
  }
}
