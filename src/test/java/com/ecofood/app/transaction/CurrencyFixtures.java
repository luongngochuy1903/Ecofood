package com.ecofood.app.transaction;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.ecofood.core.client.CoreCurrencyClient;
import com.ecofood.core.dto.CurrencyRates;
import java.math.BigDecimal;
import java.util.Map;

public final class CurrencyFixtures {
  private CurrencyFixtures() {}

  public static final CurrencyRates RATES = new CurrencyRates(Map.of("USD", BigDecimal.ONE,
      "VND", new BigDecimal("25000"), "THB", new BigDecimal("35"), "EUR", new BigDecimal("0.8")));

  /** A currency client whose every Tenant uses {@code tenantCurrency}. */
  public static CoreCurrencyClient client(String tenantCurrency) {
    var client = mock(CoreCurrencyClient.class);
    lenient().when(client.rates()).thenReturn(RATES);
    lenient().when(client.tenantCurrency(any())).thenReturn(tenantCurrency);
    return client;
  }
}
