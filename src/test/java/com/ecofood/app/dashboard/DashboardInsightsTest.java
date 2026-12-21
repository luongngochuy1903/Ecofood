package com.ecofood.app.dashboard;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.ecofood.app.dashboard.service.DashboardInsights;
import com.ecofood.app.transaction.CurrencyFixtures;
import com.ecofood.core.client.CoreDashboardInvoiceClient;
import com.ecofood.core.client.CoreProductQueryClient;
import com.ecofood.core.dto.DashboardDtos;
import com.ecofood.core.dto.DashboardSale;
import com.ecofood.core.enums.DashboardPeriodEnum;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;

class DashboardInsightsTest {
  private static BigDecimal bd(String value) { return new BigDecimal(value); }

  private static DashboardSale sale(String id, String tenant, String at, String proposition) {
    var line = new DashboardSale.Line(proposition, "product", "Latte", 2, bd("100"), bd("10"), bd("5"), bd("5"),
        bd("5"), bd("5"), bd("10"), true);
    return new DashboardSale(id, tenant, Instant.parse(at), "USD", List.of(line));
  }

  @Test void splitsPeriodsAndCountsOnlyAuthorizedPropositions() {
    var catalog = mock(CoreProductQueryClient.class);
    when(catalog.imageUrls(anyCollection())).thenReturn(Map.of("product", "https://img/latte.png"));
    var invoices = mock(CoreDashboardInvoiceClient.class);
    when(invoices.sales(anySet(), any(), any())).thenReturn(List.of(
        sale("previous", "shop", "2026-09-30T16:00:00Z", "allowed"),
        // 17:00Z is already 1 October in Vietnam, so this sale belongs to Q4.
        sale("current", "shop", "2026-09-30T17:00:00Z", "allowed"),
        sale("hidden", "shop", "2026-11-01T00:00:00Z", "other")));
    var selection = new DashboardDtos.Selection(null, null, "USD", 2026, DashboardPeriodEnum.QUARTERLY, null, 4, false);
    var result = new DashboardInsights(invoices, CurrencyFixtures.client("USD"), catalog)
        .build(selection, Map.of("shop", Set.of("allowed")), Map.of("shop", "Shop"));

    assertEquals(0, bd("100").compareTo(result.current().revenue()));
    assertEquals(0, bd("40").compareTo(result.current().cost()));
    assertEquals(0, bd("60").compareTo(result.current().profit()));
    assertEquals(0, bd("60").compareTo(result.current().marginPercent()));
    assertEquals(1, result.current().invoices());
    assertEquals(1, result.previous().invoices());
    assertEquals(List.of(9, 10), result.months().stream().map(DashboardDtos.MonthFigures::month).toList());
    assertEquals("Shop", result.stores().get(0).name());
    assertEquals(2, result.products().get(0).quantity());
    assertEquals("https://img/latte.png", result.products().get(0).imageUrl());
    assertNull(result.stores().get(0).imageUrl());
  }

  @Test void noAuthorizedTenantMeansNoInvoiceRead() {
    var invoices = mock(CoreDashboardInvoiceClient.class);
    var selection = new DashboardDtos.Selection(null, null, "USD", 2026, DashboardPeriodEnum.YEARLY, null, null, false);
    var catalog = mock(CoreProductQueryClient.class);
    var result = new DashboardInsights(invoices, CurrencyFixtures.client("USD"), catalog).build(selection, Map.of(), Map.of());
    assertEquals(0, result.current().invoices());
    assertNull(result.current().marginPercent());
    verifyNoInteractions(invoices, catalog);
  }
}
