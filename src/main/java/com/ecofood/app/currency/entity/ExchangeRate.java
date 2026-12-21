package com.ecofood.app.currency.entity;

import java.math.BigDecimal;
import java.time.Instant;
import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.TypeAlias;
import org.springframework.data.mongodb.core.mapping.Document;

/** One currency and how many of its units make one US dollar. Edited directly in MongoDB. */
@Data
@Document("exchange_rate")
@TypeAlias("com.ecofood.app.currency.ExchangeRate")
public class ExchangeRate {
  @Id private String currency;
  private BigDecimal unitsPerUsd;
  private Instant updatedAt;
}
