package com.ecofood.app.customer.config;

import com.ecofood.app.transaction.entity.Invoice;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.*;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.*;
import org.springframework.data.mongodb.core.query.Criteria;

@Configuration
public class CustomerMongoConfig {
  @Bean ApplicationRunner customerIndexes(MongoTemplate mongo) {
    return args -> {
      mongo.indexOps(Invoice.class).createIndex(new Index().on("tenantId", Sort.Direction.ASC).on("invoiceHolder.userId", Sort.Direction.ASC)
          .on("receivedAt", Sort.Direction.DESC).named("ix_invoice_customer_history"));
    };
  }
}
