package com.ecofood.app.notification.service;

import com.ecofood.app.notification.entity.Notification;
import com.ecofood.app.notification.security.NotificationAccess;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Read state is shared by the tenant's admins: once one of them opens a notification it is read for all. */
@Service
@RequiredArgsConstructor
public class NotificationReadService {
  private final MongoTemplate mongo;
  private final NotificationAccess access;

  public long unreadCount() {
    var scope = access.current(); scope.requireRead();
    return mongo.count(Query.query(Criteria.where("tenantId").is(scope.tenant()).and("readAt").is(null)), Notification.class);
  }

  public void markRead(String id) {
    var scope = access.current(); scope.requireRead();
    var owned = Criteria.where("_id").is(id).and("tenantId").is(scope.tenant());
    if (!mongo.exists(Query.query(owned), Notification.class))
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Notification not found");
    // Keep the first reader's time; delivery fields are not touched.
    mongo.updateFirst(Query.query(Criteria.where("_id").is(id).and("tenantId").is(scope.tenant()).and("readAt").is(null)),
        new Update().set("readAt", Instant.now()), Notification.class);
  }
}
