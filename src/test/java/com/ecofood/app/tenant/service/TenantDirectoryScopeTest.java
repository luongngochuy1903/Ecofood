package com.ecofood.app.tenant.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import com.ecofood.app.tenant.entity.PartnerType;
import com.ecofood.app.tenant.entity.TenantEntity;
import com.ecofood.app.tenant.repository.TenantRepository;
import com.ecofood.app.userACL.entity.PartyToPartyRelationship;
import com.ecofood.core.client.CoreEnterpriseQueryClient;
import com.ecofood.core.enums.PartnerTypeEnum;
import com.ecofood.core.enums.RelationshipTypeEnum;
import com.ecofood.core.enums.TenantTypeEnum;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * Real onboarding shape (see TenantOnboardingPage / EnterpriseServiceImpl):
 *   E  ENTERPRISE (MASTER_TENANT)          ── enterprise eE OWNs eR
 *   ├─ S1 brand, MT → E
 *   └─ R  REGIONAL_ENTERPRISE (MASTER_TENANT, NO tenant-level link to E) ── enterprise eR BELONGTO eE
 *      └─ S2 brand, MT → R
 *   E2 another ENTERPRISE with its own regional R2 (must stay out of E's scope)
 */
@ExtendWith(MockitoExtension.class)
class TenantDirectoryScopeTest {

  @Mock private TenantRepository tenantRepository;
  @Mock private CoreEnterpriseQueryClient enterpriseQueryClient;

  private TenantDirectoryScope scope;

  private final ObjectId eE = new ObjectId(), eR = new ObjectId(), eE2 = new ObjectId(), eR2 = new ObjectId();
  private TenantEntity enterprise, regional, subOfEnterprise, subOfRegional, otherEnterprise, otherRegional;
  private final Map<ObjectId, TenantEntity> byId = new LinkedHashMap<>();

  @BeforeEach
  void setUp() {
    scope = new TenantDirectoryScope(tenantRepository, enterpriseQueryClient);
    enterprise = tenant("Acme Enterprise", PartnerTypeEnum.ENTERPRISE, eE, null);
    regional = tenant("Acme North", PartnerTypeEnum.REGIONAL_ENTERPRISE, eR, null);
    subOfEnterprise = tenant("Acme Brand", PartnerTypeEnum.ECOSYSTEM_PARTNER, null, enterprise.getId());
    subOfRegional = tenant("North Brand", PartnerTypeEnum.ECOSYSTEM_PARTNER, null, regional.getId());
    otherEnterprise = tenant("Other Enterprise", PartnerTypeEnum.ENTERPRISE, eE2, null);
    otherRegional = tenant("Other Region", PartnerTypeEnum.REGIONAL_ENTERPRISE, eR2, null);

    lenient().when(tenantRepository.findById(any())).thenAnswer(i -> Optional.ofNullable(byId.get(i.<ObjectId>getArgument(0))));
    lenient().when(tenantRepository.findAllById(any())).thenAnswer(i -> {
      List<TenantEntity> found = new ArrayList<>();
      for (ObjectId id : i.<Iterable<ObjectId>>getArgument(0)) if (byId.containsKey(id)) found.add(byId.get(id));
      return found;
    });
    lenient().when(enterpriseQueryClient.dashboardChildEnterpriseIds(eE.toHexString())).thenReturn(List.of(eR.toHexString()));
    lenient().when(enterpriseQueryClient.dashboardChildEnterpriseIds(eE2.toHexString())).thenReturn(List.of(eR2.toHexString()));
    lenient().when(tenantRepository.findRegionalEnterpriseTenants(any())).thenAnswer(i -> {
      Collection<ObjectId> ids = i.getArgument(0);
      return byId.values().stream()
          .filter(t -> t.getPartnerType().getPartnerTypeCode().equals(PartnerTypeEnum.REGIONAL_ENTERPRISE.name()))
          .filter(t -> ids.contains(t.getEnterpriseId()))
          .toList();
    });
    lenient().when(tenantRepository.findEnterpriseTenants()).thenReturn(List.of(enterprise, otherEnterprise));
  }

  @Test
  void anEnterpriseReachesOnlyItsOwnRegionalEnterprises() {
    assertThat(scope.regionalTenantIds(enterprise.getId())).containsExactly(regional.getId());
  }

  @Test
  void regionalAndSubTenantCallersGetNoExtraScope() {
    assertThat(scope.regionalTenantIds(regional.getId())).isEmpty();
    assertThat(scope.regionalTenantIds(subOfEnterprise.getId())).isEmpty();
    assertThat(scope.regionalTenantIds(null)).isEmpty();
  }

  @Test
  void regionalBranchCoversTheRegionalAndItsSubTenantsOnly() {
    assertThat(scope.isInRegionalBranch(regional, enterprise.getId())).isTrue();
    assertThat(scope.isInRegionalBranch(subOfRegional, enterprise.getId())).isTrue();
    // Direct sub-tenants are covered by the existing MT scope, not this branch.
    assertThat(scope.isInRegionalBranch(subOfEnterprise, enterprise.getId())).isFalse();
    assertThat(scope.isInRegionalBranch(otherRegional, enterprise.getId())).isFalse();
    // A Regional never reaches up to its Enterprise or across to a sibling.
    assertThat(scope.isInRegionalBranch(enterprise, regional.getId())).isFalse();
  }

  @Test
  void parentsResolveSubTenantsByMasterRelationAndRegionalsByOwningEnterprise() {
    var parents = scope.parents(List.of(
        enterprise.getIdAsString(), regional.getIdAsString(), subOfEnterprise.getIdAsString(),
        subOfRegional.getIdAsString(), otherRegional.getIdAsString()));

    assertThat(parents).doesNotContainKey(enterprise.getIdAsString());
    assertThat(parents.get(subOfEnterprise.getIdAsString()))
        .isEqualTo(new TenantDirectoryScope.Parent(enterprise.getIdAsString(), "Acme Enterprise", "SUB_TENANT"));
    assertThat(parents.get(subOfRegional.getIdAsString()))
        .isEqualTo(new TenantDirectoryScope.Parent(regional.getIdAsString(), "Acme North", "SUB_TENANT"));
    assertThat(parents.get(regional.getIdAsString()))
        .isEqualTo(new TenantDirectoryScope.Parent(enterprise.getIdAsString(), "Acme Enterprise", "REGIONAL_ENTERPRISE"));
    assertThat(parents.get(otherRegional.getIdAsString()))
        .isEqualTo(new TenantDirectoryScope.Parent(otherEnterprise.getIdAsString(), "Other Enterprise", "REGIONAL_ENTERPRISE"));
  }

  private TenantEntity tenant(String name, PartnerTypeEnum type, ObjectId enterpriseId, ObjectId masterTenantId) {
    TenantEntity tenant = TenantEntity.builder()
        .tenantName(name)
        .partnerType(PartnerType.builder().partnerTypeCode(type.name()).build())
        .tenantType(masterTenantId == null ? TenantTypeEnum.MASTER_TENANT : TenantTypeEnum.SUB_TENANT)
        .partyRelationships(masterTenantId == null ? new ArrayList<>() : new ArrayList<>(List.of(
            PartyToPartyRelationship.builder()
                .relationshipTypeCode(RelationshipTypeEnum.MASTER_TENANT.getCode())
                .toPartyId(masterTenantId)
                .build())))
        .build();
    tenant.setId(new ObjectId());
    if (enterpriseId != null) tenant.setEnterpriseId(enterpriseId.toHexString());
    byId.put(tenant.getId(), tenant);
    return tenant;
  }
}
