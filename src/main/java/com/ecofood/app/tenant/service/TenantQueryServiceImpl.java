package com.ecofood.app.tenant.service;

import com.ecofood.core.dto.TenantResponse;
import com.ecofood.core.enums.PartnerTypeEnum;
import com.ecofood.core.enums.RelationshipTypeEnum;
import com.ecofood.core.service.TenantQueryService;
import com.ecofood.app.tenant.entity.TenantEntity;
import com.ecofood.app.tenant.repository.TenantRepository;
import com.ecofood.app.userACL.entity.PartyToPartyRelationship;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.bson.types.ObjectId;
import org.springframework.stereotype.Service;

/**
 * Read-only tenant lookups for OTHER modules — userACL/auth must never
 * import tenant.repository.TenantRepository directly, only
 * CoreTenantQueryClient. Kept separate from TenantServiceImpl (which owns
 * onboarding orchestration and already depends on CoreUserClient)
 * specifically so userACL's UserServiceImpl can depend on tenant lookups
 * without creating a circular bean dependency.
 */
@Service
@RequiredArgsConstructor
public class TenantQueryServiceImpl implements TenantQueryService {

  private final TenantRepository tenantRepository;
  @Override public String tenantCode(String id) {
    return tenantRepository.findById(new ObjectId(id)).map(TenantEntity::getTenantCode).orElse(null);
  }

  @Override
  public TenantResponse getById(String tenantId) {
    return toResponse(
        tenantRepository
            .findById(new ObjectId(tenantId))
            .orElseThrow(() -> new IllegalArgumentException("Tenant not found: " + tenantId)));
  }

  @Override
  public List<TenantResponse> getAllByRealm(String realm) {
    return tenantRepository.findAllByRealm(realm).stream().map(this::toResponse).toList();
  }

  @Override
  public List<String> getScopedTenantIds(String tenantId) {
    return tenantRepository.findScopedTenantIds(new ObjectId(tenantId)).stream()
        .map(ObjectId::toHexString)
        .toList();
  }
  @Override public com.ecofood.core.dto.PropositionTenantReference propositionReference(String id) {
    if(id==null||!ObjectId.isValid(id))throw new IllegalArgumentException("Tenant not found");
    return commercialReference(tenantRepository.findById(new ObjectId(id)).orElseThrow(()->new IllegalArgumentException("Tenant not found")));
  }
  @Override public List<com.ecofood.core.dto.PropositionTenantReference> propositionReferences() {
    // findScopedTenantIds() per tenant would be N extra Mongo queries on top
    // of this findAll() — every Tenant's own relations are already in hand
    // here, so the same "self + any MASTER_TENANT-related sub-tenant" scope
    // findScopedTenantIds() computes in Mongo is instead computed in-memory,
    // once, from this single query's results.
    var allTenants = tenantRepository.findAll();
    var scopeIndex = scopeIndex(allTenants);
    return allTenants.stream().filter(t -> !Boolean.TRUE.equals(t.getDeleted())).map(t -> commercialReference(t, scopeIndex)).toList();
  }
  /** self + any non-deleted Tenant with a MASTER_TENANT-coded relation pointing at it — same scope {@link #getScopedTenantIds} computes per id, indexed for every Tenant in {@code allTenants} at once. */
  private Map<ObjectId, List<String>> scopeIndex(List<TenantEntity> allTenants) {
    Map<ObjectId, List<ObjectId>> subTenantsByMaster = new HashMap<>();
    for (var t : allTenants) {
      if (Boolean.TRUE.equals(t.getDeleted())) continue;
      for (var r : t.getPartyRelationships() == null ? List.<PartyToPartyRelationship>of() : t.getPartyRelationships())
        if (RelationshipTypeEnum.MASTER_TENANT.getCode().equals(r.getRelationshipTypeCode()) && r.getToPartyId() != null)
          subTenantsByMaster.computeIfAbsent(r.getToPartyId(), k -> new ArrayList<>()).add(t.getId());
    }
    Map<ObjectId, List<String>> scope = new HashMap<>();
    for (var t : allTenants) {
      if (Boolean.TRUE.equals(t.getDeleted())) continue;
      var ids = new ArrayList<ObjectId>();
      ids.add(t.getId());
      ids.addAll(subTenantsByMaster.getOrDefault(t.getId(), List.of()));
      scope.put(t.getId(), ids.stream().map(ObjectId::toHexString).toList());
    }
    return scope;
  }
  private com.ecofood.core.dto.PropositionTenantReference commercialReference(TenantEntity tenant) {
    return commercialReference(tenant, null);
  }
  /** Same as {@link #commercialReference(TenantEntity)}, but resolves the Tenant's scope from a pre-built {@link #scopeIndex} instead of calling {@link #getScopedTenantIds} itself. */
  private com.ecofood.core.dto.PropositionTenantReference commercialReference(TenantEntity tenant, Map<ObjectId, List<String>> scopeIndex) {
    var relations=(tenant.getPartyRelationships()==null?List.<com.ecofood.app.userACL.entity.PartyToPartyRelationship>of():tenant.getPartyRelationships()).stream()
        .map(r -> new com.ecofood.core.dto.PartyRelationshipResponse(r.getToPartyId()==null?null:r.getToPartyId().toHexString(),r.getRelationshipTypeCode(),r.getRelationshipReferenceName())).toList();
    var scopedTenantIds = scopeIndex == null ? getScopedTenantIds(tenant.getIdAsString()) : scopeIndex.getOrDefault(tenant.getId(), List.of(tenant.getIdAsString()));
    return new com.ecofood.core.dto.PropositionTenantReference(tenant.getIdAsString(),tenant.getTenantName(),tenant.getEnterpriseIdAsString(),
        tenant.getPartnerType()==null?null:PartnerTypeEnum.valueOf(tenant.getPartnerType().getPartnerTypeCode()),tenant.getTenantType(),scopedTenantIds,relations,Boolean.TRUE.equals(tenant.getDeleted()),TenantCountry.resolve(tenant));
  }

  private TenantResponse toResponse(TenantEntity tenant) {
    return TenantResponse.builder()
        .id(tenant.getIdAsString())
        .tenantName(tenant.getTenantName())
          .country(TenantCountry.resolve(tenant))
        .realm(tenant.getRealm())
        .clientId(tenant.getClientId())
        .enterpriseId(tenant.getEnterpriseIdAsString())
        .domainUrl(tenant.getDomainUrl())
        .tenantType(tenant.getTenantType())
        .partnerTypeCode(
            tenant.getPartnerType() != null ? PartnerTypeEnum.valueOf(tenant.getPartnerType().getPartnerTypeCode()) : null)
        .build();
  }
}
