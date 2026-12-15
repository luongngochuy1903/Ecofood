package com.ecofood.app.notification;

import static com.ecofood.app.notification.NotificationFixtures.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.ecofood.app.notification.config.NotificationSettings;
import com.ecofood.app.notification.entity.Notification;
import com.ecofood.app.notification.integration.NotificationDirectory;
import com.ecofood.app.notification.security.NotificationAccess;
import com.ecofood.app.notification.service.NotificationManagementImpl;
import com.ecofood.app.notification.service.NotificationProcessor;
import com.ecofood.app.notification.service.NotificationRecipients;
import com.ecofood.app.userACL.entity.*;
import com.ecofood.core.dto.NotificationDtos;
import com.ecofood.core.security.AuthenticationContext;
import com.ecofood.core.service.UserAccessService.UserAccessClaims;
import java.util.*;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.web.server.ResponseStatusException;

class NotificationSecurityTest {
  @Test void allAdminRolesCanUseNotificationWithMatchingLiveRoleAndTenantPermissions() {
    var directory=mock(NotificationDirectory.class); var user=user();
    when(directory.user(USER,TENANT)).thenReturn(user);
    var permissions=List.of(NotificationAccess.READ,NotificationAccess.RETRY);
    try(var token=mockStatic(AuthenticationContext.class)) {
      token.when(AuthenticationContext::getTenantId).thenReturn(new ObjectId(TENANT));
      token.when(AuthenticationContext::getUserId).thenReturn(new ObjectId(USER));
      token.when(AuthenticationContext::getPermissions).thenReturn(permissions);
      for(String role:List.of("TENANT_ADMIN","MASTER_ADMIN","ENTERPRISE_ADMIN","ECO_ADMIN")) {
        when(directory.claims(user,TENANT)).thenReturn(new UserAccessClaims(List.of(role),permissions,List.of()));
        token.when(AuthenticationContext::getRoles).thenReturn(List.of(role));
        var scope=new NotificationAccess(directory).current();
        assertTrue(scope.read()); assertTrue(scope.retry()); assertEquals(TENANT,scope.tenant());
      }
    }
  }
  @Test void ecoAdminAllowedOnlyWithMatchingLiveRoleAndPermissionsInCurrentTenant() {
    var directory = mock(NotificationDirectory.class); var user = user();
    when(directory.user(USER, TENANT)).thenReturn(user);
    var permissions = List.of(NotificationAccess.READ, NotificationAccess.RETRY);
    when(directory.claims(user, TENANT)).thenReturn(new UserAccessClaims(List.of("ECO_ADMIN"), permissions, List.of()));
    try (var token = mockStatic(AuthenticationContext.class)) {
      token.when(AuthenticationContext::getTenantId).thenReturn(new ObjectId(TENANT));
      token.when(AuthenticationContext::getUserId).thenReturn(new ObjectId(USER));
      token.when(AuthenticationContext::getRoles).thenReturn(List.of("ECO_ADMIN"));
      token.when(AuthenticationContext::getPermissions).thenReturn(permissions);
      var scope = new NotificationAccess(directory).current();
      assertTrue(scope.read()); assertTrue(scope.retry()); assertEquals(TENANT, scope.tenant());
      token.when(AuthenticationContext::getPermissions).thenReturn(List.of());
      var noPermissions = new NotificationAccess(directory).current();
      assertFalse(noPermissions.read()); assertFalse(noPermissions.retry());
      token.when(AuthenticationContext::getPermissions).thenReturn(permissions);
      when(directory.claims(user, TENANT)).thenReturn(new UserAccessClaims(List.of("ECO_ADMIN"), List.of(), List.of()));
      assertFalse(new NotificationAccess(directory).current().read());
      when(directory.claims(user, TENANT)).thenReturn(new UserAccessClaims(List.of("TENANT_ADMIN"), permissions, List.of()));
      var notificationAccess1 = new NotificationAccess(directory);
      assertThrows(ResponseStatusException.class, () -> notificationAccess1.current());
      when(directory.user(USER, TENANT)).thenReturn(null);
      var notificationAccess2 = new NotificationAccess(directory);
      assertThrows(ResponseStatusException.class, () -> notificationAccess2.current());
    }
  }
  @Test void requiresLiveTenantAdminAndExplicitPermissions() {
    var directory = mock(NotificationDirectory.class); var user = user();
    when(directory.user(USER, TENANT)).thenReturn(user);
    when(directory.claims(user, TENANT)).thenReturn(new UserAccessClaims(List.of("TENANT_ADMIN"), List.of(NotificationAccess.READ), List.of()));
    try (var token = mockStatic(AuthenticationContext.class)) {
      token.when(AuthenticationContext::getTenantId).thenReturn(new ObjectId(TENANT)); token.when(AuthenticationContext::getUserId).thenReturn(new ObjectId(USER));
      token.when(AuthenticationContext::getRoles).thenReturn(List.of("TENANT_ADMIN"));
      token.when(AuthenticationContext::getPermissions).thenReturn(List.of(NotificationAccess.READ, NotificationAccess.RETRY));
      var scope = new NotificationAccess(directory).current(); assertTrue(scope.read()); assertFalse(scope.retry());
      assertThrows(ResponseStatusException.class, scope::requireRetry);
      when(directory.claims(user, TENANT)).thenReturn(new UserAccessClaims(List.of("TENANT_EMPLOYEE"), List.of(NotificationAccess.READ), List.of()));
      var notificationAccess3 = new NotificationAccess(directory);
      assertThrows(ResponseStatusException.class, () -> notificationAccess3.current());
    }
  }
  @Test void tokenCannotGrantAccessToAnotherTenantOrRevokedMembership() {
    var directory = mock(NotificationDirectory.class);
    try (var token = mockStatic(AuthenticationContext.class)) {
      token.when(AuthenticationContext::getTenantId).thenReturn(new ObjectId(OTHER)); token.when(AuthenticationContext::getUserId).thenReturn(new ObjectId(USER));
      var notificationAccess4 = new NotificationAccess(directory);
      assertThrows(ResponseStatusException.class, () -> notificationAccess4.current());
      verify(directory).user(USER, OTHER); verify(directory, never()).claims(any(), any());
    }
  }
  @Test void recipientMustBeUserInExactTenantAndNotDeleted() {
    var user = user(); assertTrue(NotificationDirectory.belongs(user, TENANT)); assertFalse(NotificationDirectory.belongs(user, OTHER));
    user.setDeleted(true); assertFalse(NotificationDirectory.belongs(user, TENANT));
  }
  @Test void notificationIdIncludesRuleAndCanonicalRecipient() {
    assertNotEquals(NotificationProcessor.deliveryId("event", "rule", "a@x.com"), NotificationProcessor.deliveryId("event", "rule2", "a@x.com"));
    assertEquals(NotificationProcessor.deliveryId("event", "rule", "a@x.com"), NotificationProcessor.deliveryId("event", "rule", "a@x.com"));
  }
  @Test void queuedEmailsOfAnUnknownTypeAreNeverSent() {
    var directory=mock(NotificationDirectory.class);
    assertFalse(new NotificationRecipients(directory).stillAllowed(delivery()));
    verifyNoInteractions(directory);
  }
  @Test void emailValidationRejectsInjectedHeaderAndLists() {
    assertFalse(NotificationSettings.validEmail("one@example.org\r\nBcc:two@example.org"));
    assertFalse(NotificationSettings.validEmail("one@example.org,two@example.org"));
  }
  @Test void apiQueriesAreTenantScopedAndManualRetryCannotRetrySent() {
    var mongo = mock(MongoTemplate.class); var access = mock(NotificationAccess.class);
    when(access.current()).thenReturn(new NotificationAccess.Scope(TENANT, USER, true, true));
    var service = new NotificationManagementImpl(mongo, access);
    var sent = delivery(); sent.setStatus("SENT"); when(mongo.findOne(any(Query.class), eq(Notification.class))).thenReturn(sent);
    var retryRequest1 = new NotificationDtos.RetryRequest(false);
    assertThrows(ResponseStatusException.class, () -> service.retry("delivery", retryRequest1));
    var query = org.mockito.ArgumentCaptor.forClass(Query.class); verify(mongo).findOne(query.capture(), eq(Notification.class)); assertEquals(TENANT, query.getValue().getQueryObject().getString("tenantId"));
  }
  @Test void ambiguousDeliveryRequiresExplicitAcknowledgment() {
    var mongo = mock(MongoTemplate.class); var access = mock(NotificationAccess.class);
    when(access.current()).thenReturn(new NotificationAccess.Scope(TENANT, USER, true, true));
    var failed = delivery(); failed.setStatus("FAILED"); failed.setDeliveryUncertain(true);
    when(mongo.findOne(any(Query.class), eq(Notification.class))).thenReturn(failed);
    var service = new NotificationManagementImpl(mongo, access);
    var retryRequest2 = new NotificationDtos.RetryRequest(false);
    assertThrows(ResponseStatusException.class, () -> service.retry("delivery", retryRequest2));
    verify(mongo, never()).findAndModify(any(), any(), any(), eq(Notification.class));
  }
}
