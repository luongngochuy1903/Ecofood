package com.ecofood.app.notification.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Errors of the notification API. */
public final class NotificationTemplate {
  private NotificationTemplate() {}
  static ResponseStatusException bad(String message) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, message); }
}
