package com.ecofood.app.notification;

import static com.ecofood.app.notification.NotificationFixtures.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.ecofood.app.config.GlobalExceptionHandler;
import com.ecofood.app.notification.controller.NotificationController;
import com.ecofood.app.notification.entity.Notification;
import com.ecofood.app.notification.exception.NotificationApiErrors;
import com.ecofood.app.notification.security.NotificationAccess;
import com.ecofood.app.notification.service.NotificationManagementImpl;
import com.ecofood.app.submission.entity.Submission;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** Authentication filter is covered by existing auth tests; exercise feature authorization here. */
class NotificationApiTest {
  MongoTemplate mongo;
  NotificationAccess access;
  MockMvc mvc;
  @BeforeEach void setup() {
    mongo = mock(MongoTemplate.class); access = mock(NotificationAccess.class);
    when(access.current()).thenReturn(new NotificationAccess.Scope(TENANT, USER, true, true));
    var service = new NotificationManagementImpl(mongo, access);
    mvc = MockMvcBuilders.standaloneSetup(new NotificationController(service)).setControllerAdvice(new NotificationApiErrors(), new GlobalExceptionHandler()).build();
  }
  @Test void historyUsesScopeNotTenantHeaderAndCannotAcceptSentFromFrontend() throws Exception {
    when(mongo.find(any(Query.class), eq(Notification.class))).thenReturn(List.of());
    mvc.perform(get("/api/v1/notifications").header("X-Tenant-Id", OTHER)).andExpect(status().isOk()).andExpect(jsonPath("$.content").isArray());
    verify(mongo).find(argThat((Query q) -> TENANT.equals(q.getQueryObject().getString("tenantId"))), eq(Notification.class));
    mvc.perform(put("/api/v1/notifications/delivery").contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"SENT\"}")).andExpect(status().isMethodNotAllowed());
  }
  @Test void existingNotificationHistoryAndDetailResolveComplaintReferenceFromTenantScopedSubmission() throws Exception {
    var notice=delivery(); notice.setType("COMPLAINT_CREATED");
    var source=new Submission("event","COMPLAINT_CREATED",java.time.Instant.now(),TENANT,"COMPLAINT","complaint-123",null,null,null,0);
    when(mongo.find(any(Query.class),eq(Notification.class))).thenReturn(List.of(notice));
    when(mongo.findOne(any(Query.class),eq(Notification.class))).thenReturn(notice);
    when(mongo.find(any(Query.class),eq(Submission.class))).thenReturn(List.of(source));
    mvc.perform(get("/api/v1/notifications")).andExpect(status().isOk()).andExpect(jsonPath("$.content[0].complaintId").value("complaint-123"));
    mvc.perform(get("/api/v1/notifications/delivery")).andExpect(status().isOk()).andExpect(jsonPath("$.complaintId").value("complaint-123"));
    verify(mongo,times(2)).find(argThat((Query q)->TENANT.equals(q.getQueryObject().getString("tenantId")) && "COMPLAINT".equals(q.getQueryObject().getString("sourceType"))),eq(Submission.class));
  }
  @Test void sourceFromAnotherTenantOrEventCannotSupplyComplaintNavigationTarget() throws Exception {
    var notice=delivery(); notice.setType("COMPLAINT_CREATED");
    when(mongo.findOne(any(Query.class),eq(Notification.class))).thenReturn(notice);
    when(mongo.find(any(Query.class),eq(Submission.class))).thenReturn(List.of(
        new Submission("event","COMPLAINT_CREATED",java.time.Instant.now(),OTHER,"COMPLAINT","private",null,null,null,0)));
    mvc.perform(get("/api/v1/notifications/delivery")).andExpect(status().isOk()).andExpect(jsonPath("$.complaintId").doesNotExist());
    when(mongo.find(any(Query.class),eq(Submission.class))).thenReturn(List.of(
        new Submission("event","INVOICE_PAID",java.time.Instant.now(),TENANT,"COMPLAINT","invalid",null,null,null,0)));
    mvc.perform(get("/api/v1/notifications/delivery")).andExpect(status().isOk()).andExpect(jsonPath("$.complaintId").doesNotExist());
  }
  @Test void retryPermissionIsCheckedBeforeMongoAccess() throws Exception {
    when(access.current()).thenReturn(new NotificationAccess.Scope(TENANT, USER, true, false));
    mvc.perform(post("/api/v1/notifications/delivery/retry").contentType(MediaType.APPLICATION_JSON).content("{\"acknowledgeDuplicateRisk\":false}")).andExpect(status().isForbidden());
    verifyNoInteractions(mongo);
  }
  @Test void malformedPayloadAndInvalidDateAreBadRequestsWithoutRawInputInResponse() throws Exception {
    mvc.perform(post("/api/v1/notifications/delivery/retry").contentType(MediaType.APPLICATION_JSON).content("{bad-json"))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("Request body is not valid JSON."));
    mvc.perform(get("/api/v1/notifications").param("from", "not-an-instant")).andExpect(status().isBadRequest());
    verifyNoInteractions(mongo);
  }
}
