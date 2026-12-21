package com.ecofood.app.currency.config;

import com.ecofood.app.currency.entity.ExchangeRate;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;

/** Seeds the missing exchange rates; a stored rate is never overwritten. */
@Configuration
public class CurrencyMongoConfig {
  /** Approximate starting values, meant to be corrected in the exchange_rate collection. */
  static final Map<String, String> DEFAULTS = Map.of("USD", "1", "VND", "25400", "THB", "34",
      "SGD", "1.29", "EUR", "0.86", "JPY", "150", "GBP", "0.75");

  @Bean
  ApplicationRunner exchangeRateSeed(MongoTemplate mongo) {
    return arguments -> DEFAULTS.forEach((code, value) -> {
      if (mongo.findById(code, ExchangeRate.class) != null) return;
      var rate = new ExchangeRate();
      rate.setCurrency(code);
      rate.setUnitsPerUsd(new BigDecimal(value));
      rate.setUpdatedAt(Instant.now());
      try {
        mongo.insert(rate);
      } catch (DuplicateKeyException alreadySeeded) {
        // Another instance started at the same moment.
      }
    });
  }
}
