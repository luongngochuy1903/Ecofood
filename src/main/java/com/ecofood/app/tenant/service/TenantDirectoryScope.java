package com.ecofood.app.tenant.service;

import com.ecofood.app.tenant.entity.TenantEntity;
import com.ecofood.app.tenant.repository.TenantRepository;
import com.ecofood.core.client.CoreEnterpriseQueryClient;
import com.ecofood.core.dto.TenantDirectoryEntryResponse;
import com.ecofood.core.enums.PartnerTypeEnum;
import com.ecofood.core.enums.RelationshipTypeEnum;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.bson.types.ObjectId;
import org.springframework.stereotype.Component;

/**
 * Tenant-directory-only view of the tenant hierarchy. An Enterprise reaches
 * its Regional Enterprises through the Enterprise records (Enterprise OWN /
 * Regional BELONGTO — see EnterpriseServiceImpl.createEnterprise), never
 * through a tenant-level MASTER_TENANT relation (both are onboarded as
 * MASTER_TENANT, see TenantOnboardingPage), so the MT-only directory scope
 * missed them and every sub-tenant underneath them.
 *
 * <p>Deliberately separate from TenantRepositoryImpl.scopeCriteria /
 * TenantQueryService.getScopedTenantIds — that scope also drives the user
 * directory, Data Access Rules and Proposition partners, which must not widen.
 *
 * <p>Hierarchy handled (the onboarding UI's own limits): Enterprise →
 * Regional Enterprise (one level) → their MT sub-tenants.
 */
@Component
@RequiredArgsConstructor
public class TenantDirectoryScope {

  /** How a directory row belongs to its parent — the corebe DTO's values. */
  public static final String RELATION_SUB_TENANT = TenantDirectoryEntryResponse.RELATION_SUB_TENANT;
  public static final String RELATION_REGIONAL_ENTERPRISE = TenantDirectoryEntryResponse.RELATION_REGIONAL_ENTERPRISE;

  public record Parent(String tenantId, String tenantName, String relation) {}

  private final TenantRepository tenantRepository;
  private final CoreEnterpriseQueryClient enterpriseQueryClient;

  /**
   * The Regional Enterprise tenants owned by the caller's Enterprise — empty
   * unless the caller's own tenant is a plain ENTERPRISE with an Enterprise
   * record. Together with the caller they are the directory's scope roots.
   */
  public Set<ObjectId> regionalTenantIds(ObjectId callerTenantId) {
    if (callerTenantId == null) return Set.of();
    TenantEntity caller = tenantRepository.findById(callerTenantId).orElse(null);
    if (caller == null
        || Boolean.TRUE.equals(caller.getDeleted())
        || !isPartnerType(caller, PartnerTypeEnum.ENTERPRISE)
        || caller.getEnterpriseId() == null) return Set.of();
    List<ObjectId> childEnterpriseIds =
        enterpriseQueryClient.dashboardChildEnterpriseIds(caller.getEnterpriseIdAsString()).stream()
            .filter(ObjectId::isValid)
            .map(ObjectId::new)
            .toList();
    Set<ObjectId> ids = new LinkedHashSet<>();
    for (TenantEntity regional : tenantRepository.findRegionalEnterpriseTenants(childEnterpriseIds))
      if (!callerTenantId.equals(regional.getId())) ids.add(regional.getId());
    return ids;
  }

  /** True when target is one of the caller's Regional Enterprises or a sub-tenant of one. */
  public boolean isInRegionalBranch(TenantEntity target, ObjectId callerTenantId) {
    Set<ObjectId> regional = regionalTenantIds(callerTenantId);
    if (regional.isEmpty() || target == null) return false;
    return regional.contains(target.getId())
        || masterTenantIds(target).stream().anyMatch(regional::contains);
  }

  /**
   * The parent of each listed tenant, keyed by tenant id: a sub-tenant's
   * MASTER_TENANT target, or a Regional Enterprise's owning Enterprise
   * tenant. Tenants without a parent (top-level) are absent from the map.
   */
  public Map<String, Parent> parents(Collection<String> tenantIds) {
    List<ObjectId> ids = tenantIds.stream().filter(ObjectId::isValid).map(ObjectId::new).toList();
    if (ids.isEmpty()) return Map.of();
    Map<ObjectId, ObjectId> parentOf = new HashMap<>();
    Map<ObjectId, String> relationOf = new HashMap<>();
    Map<ObjectId, ObjectId> regionalEnterpriseOf = new HashMap<>();
    for (TenantEntity tenant : tenantRepository.findAllById(ids)) {
      ObjectId master = masterTenantIds(tenant).stream().findFirst().orElse(null);
      if (master != null) {
        parentOf.put(tenant.getId(), master);
        relationOf.put(tenant.getId(), RELATION_SUB_TENANT);
      } else if (isPartnerType(tenant, PartnerTypeEnum.REGIONAL_ENTERPRISE) && tenant.getEnterpriseId() != null) {
        regionalEnterpriseOf.put(tenant.getId(), tenant.getEnterpriseId());
      }
    }
    if (!regionalEnterpriseOf.isEmpty()) {
      // No "parent of" lookup exists for an Enterprise record, so walk the
      // (few) Enterprise tenants and match each one's owned children.
      for (TenantEntity enterprise : tenantRepository.findEnterpriseTenants()) {
        Set<String> owned = new HashSet<>(enterpriseQueryClient.dashboardChildEnterpriseIds(enterprise.getEnterpriseIdAsString()));
        regionalEnterpriseOf.forEach((regionalTenantId, regionalEnterpriseId) -> {
          if (!parentOf.containsKey(regionalTenantId) && owned.contains(regionalEnterpriseId.toHexString())) {
            parentOf.put(regionalTenantId, enterprise.getId());
            relationOf.put(regionalTenantId, RELATION_REGIONAL_ENTERPRISE);
          }
        });
      }
    }
    if (parentOf.isEmpty()) return Map.of();
    Map<ObjectId, String> names = new HashMap<>();
    for (TenantEntity parent : tenantRepository.findAllById(new HashSet<>(parentOf.values())))
      if (!Boolean.TRUE.equals(parent.getDeleted())) names.put(parent.getId(), parent.getTenantName());
    Map<String, Parent> result = new HashMap<>();
    parentOf.forEach((child, parent) -> {
      if (names.containsKey(parent))
        result.put(child.toHexString(), new Parent(parent.toHexString(), names.get(parent), relationOf.get(child)));
    });
    return result;
  }

  private static List<ObjectId> masterTenantIds(TenantEntity tenant) {
    if (tenant.getPartyRelationships() == null) return List.of();
    return tenant.getPartyRelationships().stream()
        .filter(r -> RelationshipTypeEnum.MASTER_TENANT.getCode().equals(r.getRelationshipTypeCode()))
        .map(r -> r.getToPartyId())
        .filter(Objects::nonNull)
        .toList();
  }

  private static boolean isPartnerType(TenantEntity tenant, PartnerTypeEnum type) {
    return tenant.getPartnerType() != null && type.name().equals(tenant.getPartnerType().getPartnerTypeCode());
  }
}
