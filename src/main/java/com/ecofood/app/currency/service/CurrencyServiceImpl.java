package com.ecofood.app.currency.service;

import com.ecofood.app.currency.entity.ExchangeRate;
import com.ecofood.core.client.CoreTenantQueryClient;
import com.ecofood.core.dto.CurrencyRates;
import com.ecofood.core.service.CurrencyService;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import lombok.RequiredArgsConstructor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class CurrencyServiceImpl implements CurrencyService {
  private final MongoTemplate mongo;
  private final CoreTenantQueryClient tenants;

  @Override
  public CurrencyRates rates() {
    var rates = new LinkedHashMap<String, BigDecimal>();
    for (var row : mongo.findAll(ExchangeRate.class)) {
      if (row.getUnitsPerUsd() != null && row.getUnitsPerUsd().signum() > 0) {
        rates.put(row.getCurrency(), row.getUnitsPerUsd());
      }
    }
    return new CurrencyRates(rates);
  }

  @Override
  public String tenantCurrency(String tenantId) {
    return rates().forCountry(tenants.propositionReference(tenantId).country());
  }
}
