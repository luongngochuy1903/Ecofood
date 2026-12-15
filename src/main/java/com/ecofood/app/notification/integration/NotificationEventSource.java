package com.ecofood.app.notification.integration;

import com.ecofood.app.submission.entity.Submission;
import java.util.Map;

/** New business actions can supply an adapter; no listeners on arbitrary MongoDB CRUD. */
public interface NotificationEventSource {
  String event();
  Context resolve(Submission event);
  record Context(Map<String, String> values) {}
}
