package com.ecofood.app.complaint.service;

import com.ecofood.app.complaint.entity.Complaint;
import com.ecofood.app.complaint.security.ComplaintAccess;
import com.ecofood.app.customer.security.CustomerAccess;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

/** Read state lives on the complaint; updating it leaves revision and updatedAt untouched. */
@Service
@RequiredArgsConstructor
public class ComplaintReadService {
  private final MongoTemplate mongo;
  private final CustomerAccess access;

  /** Keys are "complaintId/eventId" for the signed-in customer. */
  public List<String> readEvents() {
    var actor = access.current();
    var query = Query.query(Criteria.where("customerId").is(actor.userId()).and("customerTenantId").is(actor.tenantId())
        .and("customerReadEventIds").exists(true));
    query.fields().include("customerReadEventIds");
    return mongo.find(query, Complaint.class).stream()
        .filter(c -> c.getCustomerReadEventIds() != null)
        .flatMap(c -> c.getCustomerReadEventIds().stream().map(event -> c.getId() + "/" + event))
        .toList();
  }

  /** Marks the one update the customer clicked. */
  public void markRead(String complaintId, String eventId) {
    var actor = access.current();
    var owned = Query.query(Criteria.where("_id").is(complaintId).and("customerId").is(actor.userId())
        .and("customerTenantId").is(actor.tenantId()).and("events.id").is(eventId));
    var result = mongo.updateFirst(owned, new Update().addToSet("customerReadEventIds", eventId), Complaint.class);
    if (result.getMatchedCount() == 0) {
      throw ComplaintAccess.missing();
    }
  }
}
