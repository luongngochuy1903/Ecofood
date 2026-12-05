package com.ecofood.app.enterprise.service;

import com.ecofood.core.dto.EnterpriseResponse;
import com.ecofood.core.enums.RelationshipTypeEnum;
import com.ecofood.core.service.EnterpriseQueryService;
import com.ecofood.app.enterprise.entity.EnterpriseEntity;
import com.ecofood.app.enterprise.repository.EnterpriseRepository;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.bson.types.ObjectId;
import org.springframework.stereotype.Service;

/**
 * Read-only enterprise lookups for OTHER modules — userACL must never import
 * enterprise.repository.EnterpriseRepository directly, only
 * CoreEnterpriseQueryClient. Kept separate from EnterpriseServiceImpl (which
 * owns creation) — mirrors TenantQueryServiceImpl/TenantServiceImpl's split.
 */
@Service
@RequiredArgsConstructor
public class EnterpriseQueryServiceImpl implements EnterpriseQueryService {

  private final EnterpriseRepository enterpriseRepository;

  @Override
  public EnterpriseResponse getById(String enterpriseId) {
    EnterpriseEntity enterprise =
        enterpriseRepository
            .findById(new ObjectId(enterpriseId))
            .orElseThrow(() -> new IllegalArgumentException("Enterprise not found: " + enterpriseId));
    return EnterpriseResponse.builder()
        .enterpriseId(enterprise.getIdAsString())
        .enterpriseCompanyName(enterprise.getPartyName())
        .build();
  }

  @Override
  public List<String> ownedEnterpriseIds(String enterpriseId) {
    if (enterpriseId == null || !ObjectId.isValid(enterpriseId)) return List.of();
    return enterpriseRepository
        .findById(new ObjectId(enterpriseId))
        .map(EnterpriseEntity::getPartyRelationships)
        .map(
            relationships ->
                relationships.stream()
                    .filter(r -> RelationshipTypeEnum.OWN.getCode().equals(r.getRelationshipTypeCode()))
                    .map(r -> r.getToPartyId() == null ? null : r.getToPartyId().toHexString())
                    .filter(Objects::nonNull)
                    .toList())
        .orElse(List.of());
  }

  @Override
  public List<String> dashboardChildEnterpriseIds(String enterpriseId) {
    if (enterpriseId == null || !ObjectId.isValid(enterpriseId)) return List.of();
    var parent = enterpriseRepository.findById(new ObjectId(enterpriseId)).orElse(null);
    if (parent == null || Boolean.TRUE.equals(parent.getDeleted())) return List.of();
    var ids = new java.util.LinkedHashSet<String>();
    if (parent.getPartyRelationships() != null) {
      var owned = parent.getPartyRelationships().stream()
          .filter(r -> RelationshipTypeEnum.OWN.getCode().equals(r.getRelationshipTypeCode()))
          .map(r -> r.getToPartyId()).filter(Objects::nonNull).toList();
      enterpriseRepository.findAllById(owned).stream().filter(e -> !Boolean.TRUE.equals(e.getDeleted()))
          .forEach(e -> ids.add(e.getIdAsString()));
    }
    enterpriseRepository.findDashboardChildren(new ObjectId(enterpriseId))
        .forEach(e -> ids.add(e.getIdAsString()));
    return List.copyOf(ids);
  }

  /**
   * Same resolution as {@link #dashboardChildEnterpriseIds(String)}, batched
   * into one findAll() total instead of up to 3 queries per id — a caller
   * resolving many enterprise ids at once (DashboardTenantHierarchy.load())
   * would otherwise repeat the single-item lookup's own-findById +
   * findAllById + findDashboardChildren queries once per id.
   */
  @Override
  public Map<String, List<String>> dashboardChildEnterpriseIds(Collection<String> enterpriseIds) {
    var validIds = enterpriseIds.stream().filter(ObjectId::isValid).map(ObjectId::new).distinct().toList();
    if (validIds.isEmpty()) return Map.of();
    var all = enterpriseRepository.findAll();
    Map<ObjectId, EnterpriseEntity> byId = new HashMap<>();
    for (var e : all) byId.put(e.getId(), e);
    // Reverse of findDashboardChildren's query: every non-deleted enterprise
    // with a BELONGTO relation pointing at a given parent, indexed by parent.
    Map<ObjectId, List<ObjectId>> dashboardChildrenByParent = new HashMap<>();
    for (var e : all) {
      if (Boolean.TRUE.equals(e.getDeleted()) || e.getPartyRelationships() == null) continue;
      for (var r : e.getPartyRelationships())
        if (RelationshipTypeEnum.BELONGTO.getCode().equals(r.getRelationshipTypeCode()) && r.getToPartyId() != null)
          dashboardChildrenByParent.computeIfAbsent(r.getToPartyId(), k -> new ArrayList<>()).add(e.getId());
    }
    Map<String, List<String>> result = new HashMap<>();
    for (var parentId : validIds) {
      var parent = byId.get(parentId);
      if (parent == null || Boolean.TRUE.equals(parent.getDeleted())) {
        result.put(parentId.toHexString(), List.of());
        continue;
      }
      var ids = new LinkedHashSet<String>();
      if (parent.getPartyRelationships() != null)
        for (var r : parent.getPartyRelationships())
          if (RelationshipTypeEnum.OWN.getCode().equals(r.getRelationshipTypeCode()) && r.getToPartyId() != null) {
            var owned = byId.get(r.getToPartyId());
            if (owned != null && !Boolean.TRUE.equals(owned.getDeleted())) ids.add(owned.getIdAsString());
          }
      for (var childId : dashboardChildrenByParent.getOrDefault(parentId, List.of())) ids.add(childId.toHexString());
      result.put(parentId.toHexString(), List.copyOf(ids));
    }
    return result;
  }
}
