package com.ecofood.app.dashboard.service;
import static com.ecofood.core.dto.DashboardDtos.*;
import com.ecofood.core.client.CoreCurrencyClient;
import com.ecofood.core.dto.CurrencyRates;
import com.ecofood.core.dto.EconomicMetricsRequest;
import com.ecofood.core.enums.DashboardPeriodEnum;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import org.springframework.stereotype.Component;
/** Sums stored Proposition actual metrics and configured expected metrics; never recalculates transaction economics. */
@Component
@lombok.RequiredArgsConstructor
public class DashboardAggregation {
  private final CoreCurrencyClient currencies;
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
    var rates = currencies.rates();
    Set<String> unconverted = new TreeSet<>();
    List<EconomicMetricsRequest> recorded = propositions.stream().filter(p -> p.actualMetrics() != null)
        .flatMap(p -> p.actualMetrics().stream()).filter(r -> r.tenantId() == null || tenants.contains(r.tenantId()))
        .filter(r -> r.currency() != null && inPeriod(selection, r)).toList();
    List<EconomicMetricsRequest> rows = convert(recorded, selection.currency(), rates, unconverted);
    // A row without a rate makes every total incomplete rather than silently smaller.
    boolean allConverted = rows.size() == recorded.size();
    var expected = expected(selection, tenants, propositions, propositionTarget);
    if (expected.status() == null) {
      var targets = convert(expected.rows(), selection.currency(), rates, unconverted);
      expected = targets.size() == expected.rows().size()
          ? new Expected(targets, null) : new Expected(List.of(), "CURRENCY_MISMATCH");
    }
    var target0 = expected;
    Map<String, Metric> metrics = new LinkedHashMap<>();
    Map<String, Function<EconomicMetricsRequest, BigDecimal>> fields = new LinkedHashMap<>();
    fields.put("revenue", EconomicMetricsRequest::revenue);
    fields.put("totalSalesVolume", EconomicMetricsRequest::totalSalesVolume);
    fields.put("profit", EconomicMetricsRequest::profit);
    fields.put("platformCost", EconomicMetricsRequest::platformCost);
    fields.forEach((name, getter) -> {
      boolean complete = allConverted && !rows.isEmpty() && rows.stream().allMatch(r -> getter.apply(r) != null);
      BigDecimal actual = complete ? rows.stream().map(getter).reduce(BigDecimal.ZERO, BigDecimal::add) : null;
      String expectedStatus = target0.status();
      BigDecimal target = null;
      if (expectedStatus == null) {
        boolean configured = target0.rows().stream().allMatch(r -> getter.apply(r) != null);
        target = configured ? target0.rows().stream().map(getter).reduce(BigDecimal.ZERO, BigDecimal::add) : null;
        expectedStatus = configured ? "CONFIGURED" : "NOT_CONFIGURED";
      }
      BigDecimal variance = actual != null && target != null ? actual.subtract(target) : null;
      boolean divisible = variance != null && target.signum() != 0;
      BigDecimal achievement = divisible ? actual.multiply(HUNDRED).divide(target, 2, RoundingMode.HALF_UP) : null;
      BigDecimal variancePercent = divisible ? variance.multiply(HUNDRED).divide(target, 2, RoundingMode.HALF_UP) : null;
      metrics.put(name, new Metric(actual, target, variance, achievement, variancePercent,
          recorded.isEmpty() ? "NO_RECORDED_TRANSACTIONS" : complete ? "COMPLETE" : "INCOMPLETE",
          expectedStatus, name.equals("totalSalesVolume") ? "PLAN" : selection.currency(), "ACTUAL", 0, 0));
    });
    return new Summary(selection, tenants.stream().sorted().toList(), metrics, null, "Asia/Ho_Chi_Minh",
        unconverted.isEmpty() ? List.of()
            : List.of("No exchange rate to " + selection.currency() + " for: " + String.join(", ", unconverted)));
  }

  /** Matching expected rows, or a non-null status explaining why no expected value can be shown. */
  private record Expected(List<EconomicMetricsRequest> rows, String status) {}

  private static Expected expected(Selection selection, Set<String> tenants, List<com.ecofood.core.dto.DashboardProposition> propositions,
                                   boolean propositionTarget) {
    List<EconomicMetricsRequest> matched = new ArrayList<>();
    boolean overlap = false, unverified = false;
    for (var p : propositions) {
      var chosen = p.expectedMetrics().stream()
          .filter(r -> propositionTarget ? r.tenantId() == null : r.tenantId() != null && tenants.contains(r.tenantId()))
          .filter(r -> inPeriod(selection, r)).distinct().toList();
      overlap |= overlaps(chosen);
      for (var r : chosen) {
        if (r.currency() == null) unverified = true;
        else matched.add(r);
      }
    }
    if (overlap) return new Expected(List.of(), "OVERLAPPING_PERIODS");
    if (unverified) return new Expected(List.of(), "CURRENCY_UNVERIFIED");
    if (matched.isEmpty()) return new Expected(List.of(), "NOT_CONFIGURED");
    return new Expected(matched, null);
  }

  /** Restates rows in {@code currency}; a row without a rate is left out and its currency reported. */
  private static List<EconomicMetricsRequest> convert(List<EconomicMetricsRequest> rows, String currency,
      CurrencyRates rates, Set<String> unconverted) {
    List<EconomicMetricsRequest> result = new ArrayList<>();
    for (var r : rows) {
      String from = r.currency();
      if (rates.convert(BigDecimal.ONE, from, currency).isEmpty()) {
        unconverted.add(from);
        continue;
      }
      UnaryOperator<BigDecimal> to = amount -> rates.convert(amount, from, currency).orElse(null);
      result.add(new EconomicMetricsRequest(r.month(), r.year(), r.totalSalesVolume(), to.apply(r.profit()),
          to.apply(r.ingredientCost()), to.apply(r.platformCost()), r.quarter(), to.apply(r.revenue()),
          r.tenantId(), currency));
    }
    return result;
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
