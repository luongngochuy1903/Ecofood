package com.ecofood.app.dashboard;
import static org.junit.jupiter.api.Assertions.*;
import com.ecofood.app.dashboard.service.DashboardAggregation;
import com.ecofood.core.dto.*;
import com.ecofood.core.dto.DashboardDtos.Selection;
import com.ecofood.core.enums.DashboardPeriodEnum;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
class DashboardAggregationTest {
  EconomicMetricsRequest row(int quarter, String tenant, String currency, String value) {
    var amount = new BigDecimal(value);
    return new EconomicMetricsRequest(null, 2026, amount, amount, null, amount, quarter, amount, tenant, currency);
  }
  @Test void sumsActualsOfEveryCurrencyConvertedByQuarterAndYear() {
    var props = List.of(new DashboardProposition("p", "P", "USD", List.of(row(1,"a","USD","10"), row(2,"a","USD","20"), row(1,"b","USD","999"), row(1,"a","VND","999"))));
    var aggregation = new DashboardAggregation(com.ecofood.app.transaction.CurrencyFixtures.client("USD"));
    var quarter = aggregation.embedded(new Selection("a",null,"USD",2026,DashboardPeriodEnum.QUARTERLY,null,1,false), "a", props);
    assertEquals(new BigDecimal("10.04"), quarter.metrics().get("revenue").actual()); // 10 USD + 999 VND
    assertEquals(Set.of("revenue","totalSalesVolume","profit","platformCost"),quarter.metrics().keySet());
    var year = aggregation.embedded(new Selection("a",null,"USD",2026,DashboardPeriodEnum.YEARLY,null,null,false), "a", props);
    assertEquals(new BigDecimal("30.04"), year.metrics().get("revenue").actual());
  }
  @Test void comparesActualsWithPropositionExpectedMetrics() {
    var props = List.of(new DashboardProposition("p", "P", "USD", List.of(row(4,"a","USD","7")),
        List.of(row(4,null,"USD","10"), row(3,null,"USD","5"))));
    var aggregation = new DashboardAggregation(com.ecofood.app.transaction.CurrencyFixtures.client("USD"));
    var q4 = aggregation.embedded(new Selection("a",null,"USD",2026,DashboardPeriodEnum.QUARTERLY,null,4,false), "a", props);
    var volume = q4.metrics().get("totalSalesVolume");
    assertEquals(new BigDecimal("10"), volume.expected());
    assertEquals("CONFIGURED", volume.expectedStatus());
    assertEquals(new BigDecimal("-3"), volume.variance());
    assertEquals(new BigDecimal("70.00"), volume.achievementPercent());
    var year = aggregation.embedded(new Selection("a",null,"USD",2026,DashboardPeriodEnum.YEARLY,null,null,false), "a", props);
    assertEquals(new BigDecimal("15"), year.metrics().get("revenue").expected());
    var vnd = aggregation.embedded(new Selection("a",null,"KRW",2026,DashboardPeriodEnum.QUARTERLY,null,4,false), "a", props);
    assertEquals("CURRENCY_MISMATCH", vnd.metrics().get("revenue").expectedStatus());
    var q1 = aggregation.embedded(new Selection("a",null,"USD",2026,DashboardPeriodEnum.QUARTERLY,null,1,false), "a", props);
    assertEquals("NOT_CONFIGURED", q1.metrics().get("revenue").expectedStatus());
  }
  @Test void partnerViewUsesOnlyPartnerTargetsAndEnterpriseViewOnlyThePropositionTarget() {
    var props = List.of(new DashboardProposition("p", "P", "USD", List.of(row(4,"a","USD","7"), row(4,"b","USD","3")),
        List.of(row(4,null,"USD","100"), row(4,"a","USD","8"), row(4,"b","USD","4"))));
    var q4 = new Selection(null,null,"USD",2026,DashboardPeriodEnum.QUARTERLY,null,4,false);
    var aggregation = new DashboardAggregation(com.ecofood.app.transaction.CurrencyFixtures.client("USD"));
    assertEquals(new BigDecimal("8"), aggregation.embedded(q4, Set.of("a"), props, false).metrics().get("revenue").expected());
    assertEquals(new BigDecimal("12"), aggregation.embedded(q4, Set.of("a","b"), props, false).metrics().get("revenue").expected());
    var regional = aggregation.embedded(q4, Set.of("regional","a","b"), props, true).metrics().get("revenue");
    assertEquals(new BigDecimal("100"), regional.expected());
    assertEquals(new BigDecimal("10"), regional.actual());
    // A partner without its own target is not compared with the Proposition-level target.
    var noTarget = aggregation.embedded(q4, Set.of("c"), props, false).metrics().get("revenue");
    assertNull(noTarget.expected());
    assertEquals("NOT_CONFIGURED", noTarget.expectedStatus());
  }
  @Test void aRowWithoutARateLeavesTheTotalIncompleteInsteadOfSmaller() {
    var props = List.of(new DashboardProposition("p", "P", "USD", List.of(row(1,"a","USD","10"), row(1,"a","KRW","999"))));
    var result = new DashboardAggregation(com.ecofood.app.transaction.CurrencyFixtures.client("USD"))
        .embedded(new Selection("a",null,"USD",2026,DashboardPeriodEnum.YEARLY,null,null,false), "a", props);
    assertNull(result.metrics().get("revenue").actual());
    assertEquals("INCOMPLETE", result.metrics().get("revenue").actualStatus());
    assertEquals(List.of("No exchange rate to USD for: KRW"), result.notices());
  }
  @Test void absentRowsDoNotInventZeroActuals() {
    var result = new DashboardAggregation(com.ecofood.app.transaction.CurrencyFixtures.client("USD")).embedded(new Selection("a",null,"USD",2026,DashboardPeriodEnum.YEARLY,null,null,false),"a",List.of());
    assertNull(result.metrics().get("revenue").actual());
  }
}
