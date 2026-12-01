package com.ecofood.app.dashboard.service;
import static com.ecofood.core.dto.DashboardDtos.*;
import com.ecofood.core.dto.EconomicMetricsRequest;
import com.ecofood.core.enums.DashboardPeriodEnum;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.function.Function;
import org.springframework.stereotype.Component;
/** Sums stored Proposition actual metrics and configured expected metrics; never recalculates transaction economics. */
@Component
public class DashboardAggregation {
  private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

  public Summary embedded(Selection selection, String tenant, List<com.ecofood.core.dto.DashboardProposition> propositions) {
    return embedded(selection, Set.of(tenant), propositions);
  }
  public Summary embedded(Selection selection, Set<String> tenants, List<com.ecofood.core.dto.DashboardProposition> propositions) {
    return embedded(selection, tenants, propositions, true);
  }
  /**
   * @param propositionTarget true: compare with the Proposition-level expected values (Enterprise /
   *     Regional Enterprise view); false: sum the targets configured for each selected partner, with
   *     no fallback to the Proposition-level target.
   */
  public Summary embedded(Selection selection, Set<String> tenants, List<com.ecofood.core.dto.DashboardProposition> propositions,
                          boolean propositionTarget) {
    List<EconomicMetricsRequest> rows = propositions.stream().filter(p -> p.actualMetrics() != null)
        .flatMap(p -> p.actualMetrics().stream()).filter(r -> r.tenantId() == null || tenants.contains(r.tenantId()))
        .filter(r -> selection.currency().equals(r.currency()) && inPeriod(selection, r)).toList();
    var expected = expected(selection, tenants, propositions, propositionTarget);
    Map<String, Metric> metrics = new LinkedHashMap<>();
    Map<String, Function<EconomicMetricsRequest, BigDecimal>> fields = new LinkedHashMap<>();
    fields.put("revenue", EconomicMetricsRequest::revenue);
    fields.put("totalSalesVolume", EconomicMetricsRequest::totalSalesVolume);
    fields.put("profit", EconomicMetricsRequest::profit);
    fields.put("platformCost", EconomicMetricsRequest::platformCost);
    fields.forEach((name, getter) -> {
      boolean complete = !rows.isEmpty() && rows.stream().allMatch(r -> getter.apply(r) != null);
      BigDecimal actual = complete ? rows.stream().map(getter).reduce(BigDecimal.ZERO, BigDecimal::add) : null;
      String expectedStatus = expected.status();
      BigDecimal target = null;
      if (expectedStatus == null) {
        boolean configured = expected.rows().stream().allMatch(r -> getter.apply(r) != null);
        target = configured ? expected.rows().stream().map(getter).reduce(BigDecimal.ZERO, BigDecimal::add) : null;
        expectedStatus = configured ? "CONFIGURED" : "NOT_CONFIGURED";
      }
      BigDecimal variance = actual != null && target != null ? actual.subtract(target) : null;
      boolean divisible = variance != null && target.signum() != 0;
      BigDecimal achievement = divisible ? actual.multiply(HUNDRED).divide(target, 2, RoundingMode.HALF_UP) : null;
      BigDecimal variancePercent = divisible ? variance.multiply(HUNDRED).divide(target, 2, RoundingMode.HALF_UP) : null;
      metrics.put(name, new Metric(actual, target, variance, achievement, variancePercent,
          rows.isEmpty() ? "NO_RECORDED_TRANSACTIONS" : complete ? "COMPLETE" : "INCOMPLETE",
          expectedStatus, name.equals("totalSalesVolume") ? "PLAN" : selection.currency(), "ACTUAL", 0, 0));
    });
    return new Summary(selection, tenants.stream().sorted().toList(), metrics, null, "Asia/Ho_Chi_Minh", List.of());
  }

  /** Matching expected rows, or a non-null status explaining why no expected value can be shown. */
  private record Expected(List<EconomicMetricsRequest> rows, String status) {}

  private static Expected expected(Selection selection, Set<String> tenants, List<com.ecofood.core.dto.DashboardProposition> propositions,
                                   boolean propositionTarget) {
    List<EconomicMetricsRequest> matched = new ArrayList<>();
    boolean overlap = false, mismatch = false, unverified = false;
    for (var p : propositions) {
      var chosen = p.expectedMetrics().stream()
          .filter(r -> propositionTarget ? r.tenantId() == null : r.tenantId() != null && tenants.contains(r.tenantId()))
          .filter(r -> inPeriod(selection, r)).distinct().toList();
      overlap |= overlaps(chosen);
      for (var r : chosen) {
        if (r.currency() == null) unverified = true;
        else if (!selection.currency().equals(r.currency())) mismatch = true;
        else matched.add(r);
      }
    }
    if (overlap) return new Expected(List.of(), "OVERLAPPING_PERIODS");
    if (mismatch) return new Expected(List.of(), "CURRENCY_MISMATCH");
    if (unverified) return new Expected(List.of(), "CURRENCY_UNVERIFIED");
    if (matched.isEmpty()) return new Expected(List.of(), "NOT_CONFIGURED");
    return new Expected(matched, null);
  }

  private static boolean inPeriod(Selection selection, EconomicMetricsRequest r) {
    return Objects.equals(r.year(), selection.year())
        && (selection.period() == DashboardPeriodEnum.YEARLY
            || Objects.equals(r.quarter(), selection.quarter())
            || r.month() != null && selection.months().contains(r.month()));
  }

  /** A quarterly target and a monthly target inside that quarter would be counted twice. */
  private static boolean overlaps(List<EconomicMetricsRequest> rows) {
    Set<String> quarters = new HashSet<>(), monthQuarters = new HashSet<>();
    for (var r : rows) {
      String owner = r.tenantId() + "/" + r.year() + "/";
      if (r.quarter() != null) quarters.add(owner + r.quarter());
      else if (r.month() != null) monthQuarters.add(owner + ((r.month() - 1) / 3 + 1));
    }
    return quarters.stream().anyMatch(monthQuarters::contains);
  }
}
