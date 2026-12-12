package com.ecofood.app.notification.service;

import java.util.*;
import java.util.regex.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** Plain text only. Dynamic values never become HTML or SMTP headers. */
@Component
public class NotificationTemplate {
  private static final Pattern TOKEN = Pattern.compile("\\{([A-Za-z][A-Za-z0-9]*)}");
  public String render(String text, Map<String, String> values, boolean header) {
    Matcher matcher = TOKEN.matcher(text);
    StringBuffer result = new StringBuffer();
    while (matcher.find()) {
      String value = values.get(matcher.group(1));
      if (value == null || value.isBlank()) throw new IllegalStateException("TEMPLATE_DATA_MISSING");
      if (header) value = value.replace('\r', ' ').replace('\n', ' ');
      matcher.appendReplacement(result, Matcher.quoteReplacement(value));
    }
    matcher.appendTail(result); return result.toString();
  }
  static ResponseStatusException bad(String message) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, message); }
}
