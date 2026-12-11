package com.ecofood.app.notification.service;

import com.ecofood.app.notification.entity.Notification;
import com.ecofood.app.notification.security.NotificationAccess;
import com.ecofood.app.submission.entity.Submission;
import com.ecofood.core.dto.NotificationDtos;
import com.ecofood.core.service.NotificationManagementService;
import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class NotificationManagementImpl implements NotificationManagementService {
  private static final String TENANT_ID = "tenantId";
  private static final String STATUS = "status";
  private final MongoTemplate mongo;
  private final NotificationAccess access;
  @Override
  public Map<String, Object> capabilities() {
    var scope = access.current();
    return Map.of("read", scope.read(), "retry", scope.retry());
  }
  @Override
  public NotificationDtos.Page<Notification> history(String event, String status, Instant from, Instant to, int page, int size) {
    var scope = access.current(); scope.requireRead();
    if (com.ecofood.app.config.ApiErrors.pagination(page, size, 100000, 100) != null)
      throw NotificationTemplate.bad(com.ecofood.app.config.ApiErrors.pagination(page, size, 100000, 100));
    Query query = Query.query(Criteria.where(TENANT_ID).is(scope.tenant()));
    if (event != null && !event.isBlank()) query.addCriteria(Criteria.where("type").is(event));
    if (status != null && !status.isBlank()) query.addCriteria(Criteria.where(STATUS).is(status));
    if (from != null || to != null) { var period = Criteria.where("createdAt");
      if (from != null) {
        period.gte(from);
      }
      if (to != null) {
        period.lte(to);
      }
      query.addCriteria(period); }
    var rows = mongo.find(query.with(Sort.by(Sort.Direction.DESC, "createdAt", "id")).skip((long) page * size).limit(size + 1), Notification.class);
    var content=List.copyOf(rows.subList(0, Math.min(size, rows.size())));
    attachComplaintReferences(content,scope.tenant());
    return new NotificationDtos.Page<>(content, page, size, rows.size() > size);
  }
  @Override
  public Notification detail(String id) {
    var scope = access.current(); scope.requireRead();
    var result = mongo.findOne(Query.query(Criteria.where("_id").is(id).and(TENANT_ID).is(scope.tenant())), Notification.class);
    if (result == null) {
      throw missing();
    }
    attachComplaintReferences(List.of(result),scope.tenant());
    return result;
  }
  private void attachComplaintReferences(List<Notification> notifications,String tenant) {
    var ids=notifications.stream().filter(n->ComplaintEmailRenderer.supports(n.getType()))
        .map(Notification::getSubmissionId).filter(Objects::nonNull).distinct().toList();
    if(ids.isEmpty()) return;
    var events=mongo.find(Query.query(Criteria.where("_id").in(ids).and(TENANT_ID).is(tenant).and("sourceType").is("COMPLAINT")),Submission.class);
    Map<String,Submission> sources=new HashMap<>();
    for(var event:events) if(tenant.equals(event.tenantId()) && "COMPLAINT".equals(event.sourceType())) sources.put(event.id(),event);
    for(var notice:notifications) {
      var event=sources.get(notice.getSubmissionId());
      if(event!=null && tenant.equals(notice.getTenantId()) && Objects.equals(event.event(),notice.getType())) notice.setComplaintId(event.sourceId());
    }
  }
  @Override
  public Notification retry(String id, NotificationDtos.RetryRequest input) {
    var scope = access.current(); scope.requireRetry(); var current = detail(id);
    if ("INVOICE_PAID".equals(current.getType())) throw NotificationTemplate.bad("INVOICE_PAID notifications are no longer supported");
    if (!"FAILED".equals(current.getStatus())) throw new ResponseStatusException(HttpStatus.CONFLICT, "Only FAILED notifications can be retried");
    if (current.isDeliveryUncertain() && (input == null || !input.acknowledgeDuplicateRisk())) throw NotificationTemplate.bad("acknowledgeDuplicateRisk is required: the previous SMTP result is uncertain");
    var result = mongo.findAndModify(Query.query(Criteria.where("_id").is(id).and(TENANT_ID).is(scope.tenant()).and(STATUS).is("FAILED").and("totalAttempts").is(current.getTotalAttempts())),
        new Update().set(STATUS, "PENDING").set("retryCount", 0).set("nextAttemptAt", Instant.now()).set("deliveryUncertain", false)
          .set("manualRetryBy", scope.actor()).set("manualRetryAt", Instant.now()), FindAndModifyOptions.options().returnNew(true), Notification.class);
    if (result == null) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, "The resource has changed; reload and try again.");
    }
    return result;
  }
  private static ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND, "Not found in the current Tenant"); }
}
