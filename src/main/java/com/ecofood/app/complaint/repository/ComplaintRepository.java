package com.ecofood.app.complaint.repository;

import com.ecofood.app.complaint.entity.Complaint;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface ComplaintRepository extends MongoRepository<Complaint, String> {
  Optional<Complaint> findByIdAndCustomerIdAndCustomerTenantId(String id, String customerId, String customerTenantId);
}
