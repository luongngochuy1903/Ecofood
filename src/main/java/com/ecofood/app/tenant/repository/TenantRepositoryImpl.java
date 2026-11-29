package com.ecofood.app.tenant.repository;

import com.ecofood.app.tenant.entity.TenantEntity;
import com.ecofood.core.enums.PartnerTypeEnum;
import com.ecofood.core.enums.RelationshipTypeEnum;
import java.util.Collection;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.bson.types.ObjectId;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class TenantRepositoryImpl implements TenantRepositoryCustom {

  private final MongoTemplate mongoTemplate;

  @Override
  public Page<TenantEntity> findDirectory(
      ObjectId scopeTenantId, boolean unrestricted, String search, Pageable pageable) {
    Query query = new Query(Criteria.where("deleted").ne(true));

    if (!unrestricted) {
      query.addCriteria(scopeCriteria(scopeTenantId));
    }

    return searchPage(query, search, pageable);
  }

  @Override
  public List<ObjectId> findScopedTenantIds(ObjectId scopeTenantId) {
    Query query = new Query(scopeCriteria(scopeTenantId)).addCriteria(Criteria.where("deleted").ne(true));
    query.fields().include("_id");
    return mongoTemplate.find(query, TenantEntity.class).stream().map(TenantEntity::getId).toList();
  }

  @Override
  public Page<TenantEntity> findDirectoryInScope(Collection<ObjectId> rootTenantIds, String search, Pageable pageable) {
    Query query = new Query(Criteria.where("deleted").ne(true));
    query.addCriteria(selfOrSubTenantOf(id -> id.in(rootTenantIds)));
    return searchPage(query, search, pageable);
  }

  @Override
  public List<TenantEntity> findRegionalEnterpriseTenants(Collection<ObjectId> enterpriseIds) {
    if (enterpriseIds == null || enterpriseIds.isEmpty()) return List.of();
    return mongoTemplate.find(
        new Query(activeOfPartnerType(PartnerTypeEnum.REGIONAL_ENTERPRISE).and("enterprise_identifier").in(enterpriseIds)),
        TenantEntity.class);
  }

  @Override
  public List<TenantEntity> findEnterpriseTenants() {
    return mongoTemplate.find(
        new Query(activeOfPartnerType(PartnerTypeEnum.ENTERPRISE).and("enterprise_identifier").ne(null)),
        TenantEntity.class);
  }

  /** Self, or any tenant with a MASTER_TENANT-coded relation pointing back at scopeTenantId. */
  private Criteria scopeCriteria(ObjectId scopeTenantId) {
    return selfOrSubTenantOf(id -> id.is(scopeTenantId));
  }

  /**
   * The tenant itself, or any tenant with a MASTER_TENANT-coded relation
   * pointing at it — `match` applies the same id condition (is / in) to both
   * the tenant's own _id and the relation's to_party_identifier.
   */
  private static Criteria selfOrSubTenantOf(UnaryOperator<Criteria> match) {
    return new Criteria()
        .orOperator(
            match.apply(Criteria.where("_id")),
            Criteria.where("party_to_party_relation")
                .elemMatch(
                    match.apply(
                        Criteria.where("relationship_type_code")
                            .is(RelationshipTypeEnum.MASTER_TENANT.getCode())
                            .and("to_party_identifier"))));
  }

  private static Criteria activeOfPartnerType(PartnerTypeEnum partnerType) {
    return Criteria.where("deleted").ne(true).and("partner_type.partner_type_code").is(partnerType.name());
  }

  /** Optional case-insensitive tenantName "contains" search, then one counted page. */
  private Page<TenantEntity> searchPage(Query query, String search, Pageable pageable) {
    if (search != null && !search.isBlank()) {
      query.addCriteria(Criteria.where("tenant_name").regex(Pattern.quote(search.trim()), "i"));
    }
    long total = mongoTemplate.count(query, TenantEntity.class);
    query.with(pageable);
    return new PageImpl<>(mongoTemplate.find(query, TenantEntity.class), pageable, total);
  }
}
