package com.ecofood.app.complaint.controller;

import com.ecofood.app.complaint.service.ComplaintReadService;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/customers/me")
public class ComplaintReadController {
  private final ComplaintReadService service;

  @GetMapping("/complaint-updates/read")
  public Map<String, List<String>> readEvents() {
    return Map.of("eventIds", service.readEvents());
  }

  @PostMapping("/complaints/{id}/events/{eventId}/read")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void markRead(@PathVariable String id, @PathVariable String eventId) {
    service.markRead(id, eventId);
  }
}
