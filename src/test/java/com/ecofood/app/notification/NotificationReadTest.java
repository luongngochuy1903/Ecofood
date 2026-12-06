package com.ecofood.app.notification;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.ecofood.app.notification.entity.Notification;
import com.ecofood.app.notification.security.NotificationAccess;
import com.ecofood.app.notification.service.NotificationReadService;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.*;
import org.springframework.web.server.ResponseStatusException;

class NotificationReadTest {
  private final MongoTemplate mongo = mock(MongoTemplate.class);
  private final NotificationAccess access = mock(NotificationAccess.class);
  private final NotificationReadService service = new NotificationReadService(mongo, access);

  private void allowed() { when(access.current()).thenReturn(new NotificationAccess.Scope("tenant", "user", false, true, false)); }

  @Test void countsUnreadForTheWholeTenant() {
    allowed();
    var query = ArgumentCaptor.forClass(Query.class);
    when(mongo.count(query.capture(), eq(Notification.class))).thenReturn(120L);
    assertEquals(120, service.unreadCount());
    assertEquals(new Document("tenantId", "tenant").append("readAt", null), query.getValue().getQueryObject());
  }
  @Test void marksOnlyAnUnreadNotificationAndOnlyItsReadTime() {
    allowed();
    when(mongo.exists(any(Query.class), eq(Notification.class))).thenReturn(true);
    var query = ArgumentCaptor.forClass(Query.class);
    var update = ArgumentCaptor.forClass(Update.class);
    service.markRead("notice");
    verify(mongo).updateFirst(query.capture(), update.capture(), eq(Notification.class));
    assertEquals(new Document("_id", "notice").append("tenantId", "tenant").append("readAt", null), query.getValue().getQueryObject());
    var set = update.getValue().getUpdateObject().get("$set", Document.class);
    assertEquals(1, update.getValue().getUpdateObject().size());
    assertEquals(java.util.Set.of("readAt"), set.keySet());
  }
  @Test void missingOrForeignTenantNotificationCannotBeMarkedRead() {
    allowed();
    assertThrows(ResponseStatusException.class, () -> service.markRead("foreign"));
    verify(mongo, never()).updateFirst(any(Query.class), any(Update.class), eq(Notification.class));
  }
  @Test void deniedReadPermissionDoesNotQueryOrWriteAnything() {
    when(access.current()).thenReturn(new NotificationAccess.Scope("tenant", "user", false, false, false));
    assertThrows(ResponseStatusException.class, service::unreadCount);
    assertThrows(ResponseStatusException.class, () -> service.markRead("notice"));
    verifyNoInteractions(mongo);
  }
}
