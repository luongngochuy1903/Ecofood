package com.ecofood.app.notification.service;

import com.ecofood.app.notification.integration.NotificationDirectory;
import com.ecofood.app.submission.entity.Submission;
import java.nio.charset.StandardCharsets;
import java.net.URLEncoder;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.*;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** Complaint presentation only. No event creation, recipient selection or delivery decisions. */
@Component
@RequiredArgsConstructor
public class ComplaintEmailRenderer {
  private final ComplaintEmailBranding branding;
  private final NotificationDirectory directory;
  private static final Pattern TOKEN = Pattern.compile("\\{\\{([A-Za-z]+)}}");
  private static final String CREATED = "COMPLAINT_CREATED";
  private static final String RESOLVED = "COMPLAINT_RESOLVED";
  private static final Map<String, Definition> TEMPLATES = Map.of(
      CREATED, new Definition("complaint-submitted", "New Complaint Submitted", "New Complaint Submitted", "A new complaint requires your attention.", "Review Complaint", "Complaint Description", "Submitted"),
      "COMPLAINT_ACCEPTED", new Definition("complaint-accepted", "Complaint Accepted", "Your Complaint Has Been Accepted", "Our support team is now handling your complaint.", "View Complaint", "Message from Support", "In Progress"),
      "COMPLAINT_RESPONDED", new Definition("complaint-responded", "New Response", "New Response to Your Complaint", "Our support team has replied to your complaint.", "View Response", "Response", null),
      "COMPLAINT_INFO_REQUESTED", new Definition("complaint-info-requested", "More Information Needed", "We Need More Information", "Please reply so we can continue with your complaint.", "Reply Now", "Information Requested", "Awaiting Your Reply"),
      "COMPLAINT_RESUMED", new Definition("complaint-resumed", "Processing Resumed", "We Have Resumed Processing Your Complaint", "Our support team is working on your complaint again.", "View Complaint", "Message from Support", "In Progress"),
      RESOLVED, new Definition("complaint-resolved", "Complaint Resolved", "Your Complaint Has Been Resolved", "Our support team has resolved your complaint.", "View Resolution", "Resolution Details", "Resolved"));
  private record Definition(String resource, String title, String subject, String subtitle, String action, String contentHeading, String statusLabel) {}
  public record Email(String subject, String html) {}
  public static boolean supports(String event) { return event != null && TEMPLATES.containsKey(event); }

  public Email render(Submission event, Map<String,String> values, NotificationRecipients.Recipient recipient) {
    var definition = TEMPLATES.get(event.event());
    if (definition == null) throw new IllegalArgumentException("Unsupported complaint email event");
    boolean admin = CREATED.equals(event.event());
    boolean resolved = RESOLVED.equals(event.event());
    // A response keeps whatever status the complaint had when it was sent.
    String statusLabel = definition.statusLabel() != null ? definition.statusLabel()
        : "WAITING_REPORTER".equals(values.get("complaintStatus")) ? "Awaiting Your Reply" : "In Progress";
    var brand = branding.resolve(event.tenantId());
    String portalTenant = admin ? event.tenantId() : values.get("customerTenantId");
    var portal = admin ? brand : branding.resolve(portalTenant);
    var user = recipient.userId() == null || portalTenant == null ? null : directory.user(recipient.userId(), portalTenant);
    String name = user == null ? "" : (Objects.toString(user.getFirstName(), "") + " " + Objects.toString(user.getLastName(), "")).trim();
    String id = values.get("complaintId");
    if (id == null || id.isBlank()) throw new IllegalStateException("TEMPLATE_DATA_MISSING");
    Map<String,String> slots = new HashMap<>();
    slots.put("title", h(definition.title())); slots.put("subtitle", h(definition.subtitle()));
    slots.put("greeting", h("Dear " + (!name.isBlank() ? name : admin ? "Support Team" : "Customer") + ","));
    slots.put("brandName", h(brand.name()));
    String logo = brand.logo() == null ? "" : "<img src=\"" + h(brand.logo()) + "\" alt=\"" + h(brand.name()) + "\" width=\"120\" style=\"display:block;max-width:120px;height:auto;margin:0 auto 12px;\">";
    slots.put("header", fragment("fragments/email-header", Map.of("logo",logo,"brandName",h(brand.name()))));
    slots.put("footer", fragment("fragments/email-footer", Map.of("year",String.valueOf(Year.now(ZoneOffset.UTC).getValue()))));
    slots.put("statusLabel", statusLabel);
    slots.put("statusColor", resolved ? "#16A34A" : "#2563EB");
    slots.put("statusBackground", resolved ? "#F0FDF4" : "#EFF6FF");
    StringBuilder rows = new StringBuilder();
    row(rows,"Complaint ID",id); row(rows,"Subject",values.get("complaintSubject"));
    row(rows,"Complaint Type", "TENANT".equals(values.get("complaintType")) ? "Service" : "ECOSYSTEM".equals(values.get("complaintType")) ? "App Platform" : null);
    if (admin) { row(rows,"Customer Name",values.get("customerName")); row(rows,"Customer Email",values.get("customerEmail")); row(rows,"Tenant",brand.name()); }
    if ("TENANT".equals(values.get("complaintType"))) row(rows,"Invoice ID",values.get("invoiceId"));
    row(rows,admin ? "Submitted At" : resolved ? "Resolved At" : "Updated At", date(event.createdAt()));
    rows.append(fragment("fragments/information-row", Map.of("label","Status", "value",fragment("fragments/status-badge", Map.of("label",slots.get("statusLabel"),"color",slots.get("statusColor"),"background",slots.get("statusBackground"))))));
    slots.put("information", fragment("fragments/complaint-information", Map.of("rows",rows.toString())));
    slots.put("introduction", fragment("complaint/"+definition.resource(), Map.of()));
    String content = values.get(admin ? "complaintDescription" : resolved ? "resolution" : "response");
    slots.put("content", content == null || content.isBlank() ? "" : fragment("fragments/content-section", Map.of("heading",definition.contentHeading(),"content",h(content).replace("\r\n","\n").replace("\r","\n").replace("\n","<br>"))));
    slots.put("closing", admin ? "<p>Please access the EcoFood Management Portal to review and process this complaint.</p>" : "<p>You can review the details and complete complaint history through the Customer Portal.</p><p>We appreciate your feedback and thank you for helping us improve the quality of our services.</p>");
    String url = portal.origin() == null ? null : portal.origin() + (admin ? "/complaints?complaintId=" : "/customer/complaints?complaintId=") + encode(id) + (!admin && portalTenant != null ? "&tenant=" + encode(portalTenant) : "");
    slots.put("action", url == null ? "" : fragment("fragments/action-button", Map.of("label",definition.action(),"url",h(url))));
    String subject = "[EcoFood] " + definition.subject() + " – " + id.replace('\r',' ').replace('\n',' ');
    return new Email(subject, fragment("layout/base-email", slots));
  }
  private void row(StringBuilder rows, String label, String value) { if (value != null && !value.isBlank()) rows.append(fragment("fragments/information-row",Map.of("label",h(label),"value",h(value)))); }
  private static String h(String value) { return EmailHtml.escape(value); }
  private static String encode(String value) { return URLEncoder.encode(value,StandardCharsets.UTF_8); }
  private static String date(Instant value) { return value == null ? null : DateTimeFormatter.ofPattern("MMM d, uuuu, HH:mm 'UTC'",Locale.ENGLISH).withZone(ZoneOffset.UTC).format(value); }
  private String fragment(String resource, Map<String,String> values) {
    try {
      String template = new ClassPathResource("templates/email/"+resource+".html").getContentAsString(StandardCharsets.UTF_8);
      Matcher matcher = TOKEN.matcher(template); StringBuilder result = new StringBuilder();
      while (matcher.find()) {
        String replacement = values.get(matcher.group(1));
        if (replacement == null) throw new IllegalStateException("TEMPLATE_DATA_MISSING");
        matcher.appendReplacement(result,Matcher.quoteReplacement(replacement));
      }
      return matcher.appendTail(result).toString();
    } catch (java.io.IOException missing) { throw new IllegalStateException("Email template unavailable",missing); }
  }
}
