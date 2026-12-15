package com.ecofood.app.notification;

import com.ecofood.app.notification.config.NotificationSettings;
import com.ecofood.app.notification.entity.Notification;
import com.ecofood.app.submission.entity.Submission;
import com.ecofood.app.userACL.entity.*;
import com.ecofood.app.userACL.entity.PartyToPartyRelationship;
import com.ecofood.app.userACL.entity.UserEntity;
import java.time.Instant;
import java.util.*;
import org.bson.types.ObjectId;

final class NotificationFixtures {
  static final String TENANT = "123456789012345678901234", OTHER = "223456789012345678901234", USER = "323456789012345678901234";
  static Submission event() { return new Submission("event", "COMPLAINT_CREATED", Instant.now(), TENANT, "COMPLAINT", "complaint", null, null, null, 0); }
  static NotificationSettings settings() { return new NotificationSettings("sender@example.org", true, 3); }
  static UserEntity user() {
    var u = new UserEntity(); u.setId(new ObjectId(USER)); u.setEmail("customer@example.org");
    u.setPartyRelationships(List.of(PartyToPartyRelationship.builder().relationshipTypeCode("TENANT").toPartyId(new ObjectId(TENANT)).build())); return u;
  }
  static Notification delivery() {
    var n = new Notification(); n.setId("delivery"); n.setTenantId(TENANT); n.setSubmissionId("event"); n.setRuleId("rule"); n.setType("INVOICE_PAID");
    n.setSendFrom("sender@example.org"); n.setSendTo("customer@example.org"); n.setSubject("Invoice"); n.setContent("Recorded");
    n.setNextAttemptAt(Instant.now().minusSeconds(1)); return n;
  }
}
