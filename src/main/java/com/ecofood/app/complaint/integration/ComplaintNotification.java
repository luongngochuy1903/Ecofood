package com.ecofood.app.complaint.integration;

import com.ecofood.app.complaint.entity.Complaint;
import com.ecofood.app.complaint.repository.ComplaintRepository;
import com.ecofood.app.complaint.security.ComplaintAccess;
import com.ecofood.app.complaint.service.ComplaintServiceImpl;
import com.ecofood.app.customer.entity.CustomerUser;
import com.ecofood.app.notification.config.NotificationSettings;
import com.ecofood.app.notification.entity.Notification;
import com.ecofood.app.notification.entity.NotificationRule;
import com.ecofood.app.notification.integration.NotificationAudience;
import com.ecofood.app.notification.integration.NotificationDirectory;
import com.ecofood.app.notification.integration.NotificationEventSource;
import com.ecofood.app.notification.service.ComplaintEmailRenderer;
import com.ecofood.app.notification.service.NotificationRecipients;
import com.ecofood.app.submission.entity.Submission;
import com.ecofood.app.submission.repository.SubmissionRepository;
import com.ecofood.core.dto.NotificationDtos;
import com.ecofood.core.enums.ComplaintTypeEnum;
import java.security.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bson.types.ObjectId;
import org.springframework.context.annotation.*;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Complaint-specific audience, reused by generation and by SMTP delivery revalidation. */
@Slf4j
@Configuration
@RequiredArgsConstructor
public class ComplaintNotification implements NotificationAudience {
  private static final String COMPLAINT_CREATED = "COMPLAINT_CREATED";
  private static final String COMPLAINT_RESOLVED = "COMPLAINT_RESOLVED";
  private static final String COMPLAINT_ACCEPTED = "COMPLAINT_ACCEPTED";
  private static final String COMPLAINT_RESPONDED = "COMPLAINT_RESPONDED";
  private static final String COMPLAINT_INFO_REQUESTED = "COMPLAINT_INFO_REQUESTED";
  private static final String COMPLAINT_RESUMED = "COMPLAINT_RESUMED";
  private final MongoTemplate mongo;
  private final ComplaintRepository complaints;
  private final SubmissionRepository submissions;
  private final NotificationDirectory directory;
  private final ComplaintAccess access;

  @Bean
  public NotificationEventSource complaintCreatedSource() {
    return source(COMPLAINT_CREATED);
  }

  @Bean
  public NotificationEventSource complaintResolvedSource() {
    return source(COMPLAINT_RESOLVED);
  }

  @Bean
  public NotificationEventSource complaintAcceptedSource() {
    return source(COMPLAINT_ACCEPTED);
  }

  @Bean
  public NotificationEventSource complaintRespondedSource() {
    return source(COMPLAINT_RESPONDED);
  }

  @Bean
  public NotificationEventSource complaintInfoRequestedSource() {
    return source(COMPLAINT_INFO_REQUESTED);
  }

  @Bean
  public NotificationEventSource complaintResumedSource() {
    return source(COMPLAINT_RESUMED);
  }

  @Override
  public boolean supports(String event) {
    return ComplaintEmailRenderer.supports(event);
  }

  private NotificationEventSource source(String type) {
    return new NotificationEventSource() {
      public String event() {
        return type;
      }

      public Context resolve(Submission event) {
        var c = require(event);
        Map<String, String> values = new HashMap<>();
        values.put("submissionId", event.id());
        values.put("eventType", event.event());
        values.put("tenantId", event.tenantId());
        values.put("complaintId", c.getId());
        values.put("complaintSubject", c.getSubject());
        values.put("complaintType", c.getComplaintType().name());
        values.put("complaintStatus", type.equals(COMPLAINT_CREATED) ? "SUBMITTED" : type.equals(COMPLAINT_RESOLVED) ? "RESOLVED" : "IN_PROGRESS");
        values.put("complaintDescription", c.getDescription());
        if (c.getCustomerTenantId() != null) {
          values.put("customerTenantId", c.getCustomerTenantId());
        }
        var customer = directory.user(c.getCustomerId(), c.getCustomerTenantId());
        if (customer != null) {
          String name = (Objects.toString(customer.getFirstName(), "") + " " + Objects.toString(customer.getLastName(), "")).trim();
          if (!name.isBlank()) {
            values.put("customerName", name);
          }
          if (customer.getEmail() != null) {
            values.put("customerEmail", customer.getEmail());
          }
        }
        if (c.getComplaintType() == ComplaintTypeEnum.TENANT) {
          values.put("invoiceId", c.getInvoiceId());
        }
        if (type.equals(COMPLAINT_RESOLVED)) {
          c.getEvents().stream().filter(e -> "RESOLVED".equals(e.eventType())).findFirst().ifPresent(e -> values.put("resolution", e.note()));
        }
        if (!type.equals(COMPLAINT_CREATED) && !type.equals(COMPLAINT_RESOLVED)) {
          var action = c.getEvents().stream()
              .filter(e -> event.id().equals(ComplaintServiceImpl.actionSubmissionId(c.getId(), type, e.id())))
              .findFirst()
              .orElseThrow(() -> new IllegalStateException("INVALID_EVENT_SOURCE"));
          values.put("complaintStatus", action.newStatus().name());
          // The audit note of an acceptance starts with internal handler ids; never email those.
          values.put("response", action.note().replaceFirst("^Assignee: [^\\n]*\\n", ""));
        }
        return new Context(null, true, Map.copyOf(values));
      }
    };
  }

  private Complaint require(Submission event) {
    if (event == null || !supports(event.event()) || !"COMPLAINT".equals(event.sourceType())) {
      throw new IllegalStateException("INVALID_EVENT_SOURCE");
    }
    var c = complaints.findById(event.sourceId()).orElse(null);
    if (c == null
        || c.getQueue() == null
        || !Objects.equals(c.getQueue().tenantId(), event.tenantId())
        || c.getHandoffs() == null
        || c.getHandoffs().stream().noneMatch(h -> h.submission().equals(event))) {
      throw new IllegalStateException("INVALID_EVENT_SOURCE");
    }
    return c;
  }

  @Override
  public void validate(String event, NotificationDtos.Recipients r, String tenant) {
    var actor = access.current();
    actor.requireManage();
    if (!actor.tenantId().equals(tenant)) {
      throw ComplaintAccess.denied();
    }
    if (r.invoiceCustomer() || !safe(r.emails()).isEmpty()) {
      throw bad("Complaint recipients must be scoped users/roles; no external emails or Invoice customer selector");
    }
    if (COMPLAINT_RESOLVED.equals(event)) {
      validateResolvedRecipients(r);
    } else {
      validateCreatedRecipients(actor, r, tenant);
    }
  }

  private void validateResolvedRecipients(NotificationDtos.Recipients r) {
    if (!Boolean.TRUE.equals(r.complaintCustomer()) || !safe(r.userIds()).isEmpty() || !safe(r.roles()).isEmpty() || !safe(r.permissions()).isEmpty()) {
      throw bad("COMPLAINT_RESOLVED requires only complaintCustomer=true");
    }
  }

  private void validateCreatedRecipients(ComplaintAccess.Actor actor, NotificationDtos.Recipients r, String tenant) {
    if (Boolean.TRUE.equals(r.complaintCustomer())) {
      throw bad("COMPLAINT_CREATED is for queue Admins only");
    }
    for (String id : safe(r.userIds())) {
      if (actor.types().stream().noneMatch(t -> access.eligible(id, tenant, t))) {
        throw bad("Recipient is not an eligible queue Admin");
      }
    }
    for (String role : safe(r.roles())) {
      if (!(role.equals("TENANT_ADMIN") && actor.types().contains(ComplaintTypeEnum.TENANT))
          && !(role.equals("ECO_ADMIN") && actor.types().contains(ComplaintTypeEnum.ECOSYSTEM))) {
        throw bad("Role is not an eligible queue Admin");
      }
    }
  }

  @Override
  public List<NotificationRecipients.Recipient> resolve(NotificationRule rule, Submission event) {
    var c = require(event);
    if (!Objects.equals(rule.getTenantId(), event.tenantId()) || !Objects.equals(rule.getEventType(), event.event())) {
      return List.of();
    }
    if (!COMPLAINT_CREATED.equals(event.event())) {
      var u = verifiedReporter(c);
      return u == null ? List.of() : List.of(new NotificationRecipients.Recipient(canonical(u.getEmail()), u.getIdAsString()));
    }
    Map<String, NotificationRecipients.Recipient> result = new TreeMap<>();
    for (var user : directory.users(event.tenantId())) {
      if (!access.eligible(user.getIdAsString(), event.tenantId(), c.getComplaintType()) || !NotificationSettings.validEmail(user.getEmail())) {
        continue;
      }
      String email = canonical(user.getEmail());
      result.put(email, new NotificationRecipients.Recipient(email, user.getIdAsString()));
    }
    return List.copyOf(result.values());
  }

  @Override
  public boolean stillAllowed(Notification notification) {
    try {
      var event = submissions.findById(notification.getSubmissionId()).orElse(null);
      var c = require(event);
      if (!Objects.equals(event.tenantId(), notification.getTenantId()) || !Objects.equals(event.event(), notification.getType())) {
        return rejected(notification, "submission tenant or type differs");
      }
      if (!COMPLAINT_CREATED.equals(event.event())) {
        var reporter = verifiedReporter(c);
        if (reporter == null) {
          return rejected(notification, "reporter is not a verified customer of this tenant");
        }
        if (!reporter.getIdAsString().equals(notification.getRecipientUserId())) {
          return rejected(notification, "recipient is not the reporter");
        }
        return canonical(reporter.getEmail()).equals(notification.getSendTo()) || rejected(notification, "reporter email changed");
      }
      if (notification.getRecipientUserId() == null || !access.eligible(notification.getRecipientUserId(), event.tenantId(), c.getComplaintType())) {
        return false;
      }
      var user = directory.user(notification.getRecipientUserId(), event.tenantId());
      return user != null && NotificationSettings.validEmail(user.getEmail()) && canonical(user.getEmail()).equals(notification.getSendTo());
    } catch (RuntimeException invalid) {
      log.warn("Complaint recipient check failed id={}", notification.getId(), invalid);
      return false;
    }
  }

  private static boolean rejected(Notification notification, String reason) {
    log.warn("Complaint recipient rejected id={} type={}: {}", notification.getId(), notification.getType(), reason);
    return false;
  }

  private CustomerUser verifiedReporter(Complaint c) {
    var u = mongo.findById(new ObjectId(c.getCustomerId()), CustomerUser.class);
    if (!NotificationDirectory.belongs(u, c.getCustomerTenantId())
        || u.getUserCategory() == null
        || !"CUSTOMER".equals(u.getUserCategory().getUserCategoryCode())
        || u.getExternalLoginId() == null
        || u.getCustomerEmailVerifiedAt() == null
        || !NotificationSettings.validEmail(u.getEmail())) {
      return null;
    }
    String digest = ComplaintServiceImpl.hash(canonical(u.getEmail()));
    return digest.equals(u.getCustomerVerifiedEmailHash()) ? u : null;
  }

  private static List<String> safe(List<String> values) {
    return values == null ? List.of() : values;
  }

  private static String canonical(String email) {
    return email.trim().toLowerCase(Locale.ROOT);
  }

  private static ResponseStatusException bad(String message) {
    return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
  }
}
