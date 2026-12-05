package com.ecofood.app.complaint;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.ecofood.app.complaint.entity.Complaint;
import com.ecofood.app.complaint.service.ComplaintReadService;
import com.ecofood.app.customer.security.CustomerAccess;
import com.mongodb.client.result.UpdateResult;
import java.util.List;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.UpdateDefinition;
import org.springframework.web.server.ResponseStatusException;

class ComplaintReadServiceTest {
  private final MongoTemplate mongo = mock(MongoTemplate.class);
  private final CustomerAccess access = mock(CustomerAccess.class);
  private final ComplaintReadService service = new ComplaintReadService(mongo, access);

  @BeforeEach void signIn() {
    when(access.current()).thenReturn(new CustomerAccess.Actor("user", "tenant", null));
  }

  @Test void listsReadEventsAsComplaintAndEventKeys() {
    var complaint = new Complaint();
    complaint.setId("c1");
    complaint.setCustomerReadEventIds(List.of("e1", "e2"));
    var query = ArgumentCaptor.forClass(Query.class);
    when(mongo.find(query.capture(), eq(Complaint.class))).thenReturn(List.of(complaint));
    assertEquals(List.of("c1/e1", "c1/e2"), service.readEvents());
    assertEquals("user", query.getValue().getQueryObject().get("customerId"));
    assertEquals("tenant", query.getValue().getQueryObject().get("customerTenantId"));
  }

  @Test void marksOnlyTheClickedEventAndTouchesNothingElse() {
    var query = ArgumentCaptor.forClass(Query.class);
    var update = ArgumentCaptor.forClass(UpdateDefinition.class);
    when(mongo.updateFirst(query.capture(), update.capture(), eq(Complaint.class))).thenReturn(UpdateResult.acknowledged(1, 1L, null));
    service.markRead("c1", "e1");
    assertEquals(new Document("_id", "c1").append("customerId", "user").append("customerTenantId", "tenant").append("events.id", "e1"),
        query.getValue().getQueryObject());
    assertEquals(new Document("$addToSet", new Document("customerReadEventIds", "e1")), update.getValue().getUpdateObject());
  }

  @Test void rejectsAnEventThatIsNotTheCustomers() {
    when(mongo.updateFirst(org.mockito.ArgumentMatchers.any(Query.class), org.mockito.ArgumentMatchers.any(UpdateDefinition.class), eq(Complaint.class)))
        .thenReturn(UpdateResult.acknowledged(0, 0L, null));
    var error = assertThrows(ResponseStatusException.class, () -> service.markRead("other", "e1"));
    assertEquals(404, error.getStatusCode().value());
  }
}
