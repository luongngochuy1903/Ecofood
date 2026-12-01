package com.ecofood.app.catalog.repository;

import com.ecofood.app.catalog.entity.ApiPublication;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface ApiPublicationRepository extends MongoRepository<ApiPublication, String> {
  Optional<ApiPublication> findByIdAndTenantId(String id, String tenantId);
}
