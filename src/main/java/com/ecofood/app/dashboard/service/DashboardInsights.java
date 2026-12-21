package com.ecofood.app.dashboard.service;

import static com.ecofood.core.dto.DashboardDtos.*;

import com.ecofood.core.client.CoreCurrencyClient;
import com.ecofood.core.client.CoreDashboardInvoiceClient;
import com.ecofood.core.client.CoreProductQueryClient;
import com.ecofood.core.dto.DashboardSale;
import com.ecofood.core.enums.DashboardPeriodEnum;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.Instant;
import java.time.ZoneId;
import java.util.*;
import java.util.function.UnaryOperator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Revenue, cost and ranking figures aggregated from accepted Invoices of already authorized Tenants. */
@Component
@RequiredArgsConstructor
public class DashboardInsights {
  private static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
  private final CoreDashboardInvoiceClient invoices;
  private final CoreCurrencyClient currencies;
  private final CoreProductQueryClient catalog;

  private static final class Total {
    private BigDecimal revenue = BigDecimal.ZERO, ingredient = BigDecimal.ZERO, packaging = BigDecimal.ZERO,
        labor = BigDecimal.ZERO, operation = BigDecimal.ZERO, marketing = BigDecimal.ZERO, platform = BigDecimal.ZERO;
    private long quantity;
    private final Set<String> invoiceIds = new HashSet<>();

    private void add(String invoiceId, DashboardSale.Line line, UnaryOperator<BigDecimal> to) {
      revenue = revenue.add(to.apply(line.revenue()));
      ingredient = ingredient.add(to.apply(line.ingredientCost()));
      packaging = packaging.add(to.apply(line.packagingCost()));
      labor = labor.add(to.apply(line.laborCost()));
      operation = operation.add(to.apply(line.operationCost()));
      marketing = marketing.add(to.apply(line.marketingFee()));
      platform = platform.add(to.apply(line.platformCost()));
      quantity += line.quantity();
      invoiceIds.add(invoiceId);
    }

    private BigDecimal cost() {
      return ingredient.add(packaging).add(labor).add(operation).add(marketing).add(platform);
    }

    private BigDecimal profit() {
      return revenue.subtract(cost());
    }
  }

  /** {@code tenantPropositions} is the authorization result: only these Tenant/Proposition pairs are counted. */
  public Insights build(Selection selection, Map<String, Set<String>> tenantPropositions, Map<String, String> tenantNames) {
    boolean quarterly = selection.period() == DashboardPeriodEnum.QUARTERLY;
    var yearStart = LocalDate.of(selection.year(), 1, 1);
    var start = quarterly ? yearStart.plusMonths((selection.quarter() - 1) * 3L) : yearStart;
    var end = quarterly ? start.plusMonths(3) : start.plusYears(1);
    var previousStart = quarterly ? start.minusMonths(3) : start.minusYears(1);
    var from = previousStart.isBefore(yearStart) ? previousStart : yearStart;

    var current = new Total();
    var previous = new Total();
    var months = new TreeMap<Integer, Total>();
    var stores = new LinkedHashMap<String, Total>();
    var products = new LinkedHashMap<String, Total>();
    var productNames = new HashMap<String, String>();
    var unconverted = new TreeSet<String>();
    long uncosted = 0;
    var rates = currencies.rates();

    var sales = tenantPropositions.isEmpty() ? List.<DashboardSale>of()
        : invoices.sales(tenantPropositions.keySet(), instant(from), instant(yearStart.plusYears(1)));
    for (var sale : sales) {
      if (sale.currency() == null || rates.convert(BigDecimal.ONE, sale.currency(), selection.currency()).isEmpty()) {
        unconverted.add(String.valueOf(sale.currency()));
        continue;
      }
      UnaryOperator<BigDecimal> to = amount -> rates.convert(amount, sale.currency(), selection.currency()).orElseThrow();
      var date = sale.receivedAt().atZone(ZONE).toLocalDate();
      boolean inPeriod = !date.isBefore(start) && date.isBefore(end);
      boolean inPrevious = !date.isBefore(previousStart) && date.isBefore(start);
      var allowed = tenantPropositions.getOrDefault(sale.tenantId(), Set.of());
      for (var line : sale.lines()) {
        if (line.propositionId() == null || !allowed.contains(line.propositionId())) continue;
        if (date.getYear() == selection.year())
          months.computeIfAbsent(date.getMonthValue(), m -> new Total()).add(sale.invoiceId(), line, to);
        if (inPrevious) previous.add(sale.invoiceId(), line, to);
        if (!inPeriod) continue;
        if (!line.costed()) uncosted++;
        current.add(sale.invoiceId(), line, to);
        stores.computeIfAbsent(sale.tenantId(), id -> new Total()).add(sale.invoiceId(), line, to);
        String product = line.productId() == null ? String.valueOf(line.productName()) : line.productId();
        if (line.productName() != null) productNames.put(product, line.productName());
        products.computeIfAbsent(product, id -> new Total()).add(sale.invoiceId(), line, to);
      }
    }

    var notices = new ArrayList<String>();
    if (!unconverted.isEmpty())
      notices.add("No exchange rate to " + selection.currency() + " for: " + String.join(", ", unconverted));
    if (uncosted > 0) notices.add(uncosted + " sale lines have no costing; their cost is counted as zero.");

    var monthly = new ArrayList<MonthFigures>();
    if (!months.isEmpty())
      for (int month = months.firstKey(); month <= months.lastKey(); month++) {
        var total = months.getOrDefault(month, new Total());
        monthly.add(new MonthFigures(selection.year(), month, total.revenue, total.cost(), total.profit()));
      }
    return new Insights(selection, figures(current), figures(previous), monthly,
        new CostBreakdown(current.ingredient, current.packaging, current.labor, current.operation, current.marketing, current.platform),
        ranking(stores, tenantNames, Map.of()),
        ranking(products, productNames, products.isEmpty() ? Map.of() : catalog.imageUrls(products.keySet())), notices);
  }

  private static Instant instant(LocalDate date) {
    return date.atStartOfDay(ZONE).toInstant();
  }

  private static Figures figures(Total total) {
    long count = total.invoiceIds.size();
    var average = count == 0 ? null : total.revenue.divide(BigDecimal.valueOf(count), 2, RoundingMode.HALF_UP);
    return new Figures(total.revenue, total.cost(), total.profit(), margin(total), count, average);
  }

  private static BigDecimal margin(Total total) {
    return total.revenue.signum() == 0 ? null
        : total.profit().multiply(BigDecimal.valueOf(100)).divide(total.revenue, 2, RoundingMode.HALF_UP);
  }

  private static List<Ranking> ranking(Map<String, Total> totals, Map<String, String> names, Map<String, String> images) {
    return totals.entrySet().stream()
        .map(e -> new Ranking(e.getKey(), names.getOrDefault(e.getKey(), e.getKey()), e.getValue().quantity,
            e.getValue().revenue, e.getValue().profit(), margin(e.getValue()), e.getValue().invoiceIds.size(),
            images.get(e.getKey())))
        .sorted(Comparator.comparing(Ranking::revenue).reversed())
        .toList();
  }
}
