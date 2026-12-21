package com.ecofood.app.transaction;

import static com.ecofood.app.transaction.CurrencyFixtures.RATES;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class CurrencyRatesTest {
  @Test void countryWithoutAStoredRateFallsBackToUsd() {
    assertEquals("VND", RATES.forCountry("VN"));
    assertEquals("EUR", RATES.forCountry("fr"));
    assertEquals("USD", RATES.forCountry("KR"));
    assertEquals("USD", RATES.forCountry(null));
  }

  @Test void convertsThroughUsdWithTheTargetsDecimals() {
    assertEquals(new BigDecimal("250000"), RATES.convert(new BigDecimal("10"), "USD", "VND").orElseThrow());
    assertEquals(new BigDecimal("1.40"), RATES.convert(new BigDecimal("1000"), "VND", "THB").orElseThrow());
    assertTrue(RATES.convert(BigDecimal.ONE, "KRW", "USD").isEmpty());
  }
}
