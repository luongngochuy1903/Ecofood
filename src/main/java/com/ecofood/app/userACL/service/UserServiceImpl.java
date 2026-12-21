package com.ecofood.app.userACL.service;

import com.ecofood.core.client.CoreEnterpriseQueryClient;
import com.ecofood.core.client.CoreTenantQueryClient;
import com.ecofood.core.dto.AssignTenantRolesRequest;
import com.ecofood.core.dto.AssignTenantRolesResponse;
import com.ecofood.core.dto.EligibleTenantResponse;
import com.ecofood.core.dto.EnterpriseResponse;
import com.ecofood.core.dto.PageResponse;
import com.ecofood.core.dto.TenantAssignmentRequest;
import com.ecofood.core.dto.TenantAssignmentResponse;
import com.ecofood.core.dto.TenantResponse;
import com.ecofood.core.dto.TenantRoleAssignmentRequest;
import com.ecofood.core.dto.TenantRoleAssignmentResult;
import com.ecofood.core.dto.RoleSummaryResponse;
import com.ecofood.core.dto.UserCreateRequest;
import com.ecofood.core.dto.UserDetailResponse;
import com.ecofood.core.dto.UserDirectoryResponse;
import com.ecofood.core.dto.UserResponse;
import com.ecofood.core.dto.UserTenantRoleAssignmentResponse;
import com.ecofood.core.entity.RoleLevel;
import com.ecofood.core.security.AuthenticationContext;
import com.ecofood.core.service.ACLService;
import com.ecofood.core.service.UserService;
import com.ecofood.app.config.BadRequestException;
import com.ecofood.app.config.ForbiddenException;
import com.ecofood.app.tenant.service.TenantKeycloakService;
import com.ecofood.app.userACL.entity.PartyToPartyRelationship;
import com.ecofood.core.enums.RelationshipTypeEnum;
import com.ecofood.app.userACL.entity.Role;
import com.ecofood.app.userACL.entity.UserCategory;
import com.ecofood.core.enums.UserCategoryEnum;
import com.ecofood.app.userACL.entity.UserEntity;
import com.ecofood.app.userACL.entity.UserRole;
import com.ecofood.app.userACL.repository.RoleRepository;
import com.ecofood.app.userACL.repository.UserRepository;
import com.ecofood.app.userACL.repository.UserRoleRepository;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bson.types.ObjectId;
import com.ecofood.app.customer.entity.CustomerUser;
import com.ecofood.core.dto.CustomerIdentityDtos;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.representations.idm.UserRepresentation;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

/**
 * Owns the actual Keycloak-user-creation logic — called directly by
 * POST /api/v1/users and internally by TenantServiceImpl's onboarding flow
 * (cross-module, via CoreUserClient), so a user is only ever mirrored into
 * Keycloak from this one place.
 *
 * A user can be assigned to MULTIPLE tenants in one call (e.g. an agency
 * admin managing several client tenants), but gets exactly ONE Keycloak
 * identity — mirrored into the FIRST assignment's tenant realm only — same
 * as DCMP's real model, confirmed by reading its actual switch-tenant flow
 * (Service_Auth's SwitchTenantAuthServiceImpl): a user never gets a second
 * Keycloak login just because they have role assignments in another tenant;
 * "switching tenant" there is purely a re-mint of DCMP's own JWT from the
 * same partyRelationships list. Every other assignment here is a pure
 * authorization record (PartyToPartyRelationship + roles), with no Keycloak
 * user of its own.
 *
 * Implements only UserService (plain, same-module-facing) — never
 * CoreUserClient directly. CoreUserClient (common.client) is a separate
 * delegating class that depends on UserService and forwards to it, so other
 * modules call the client, never this bean's concrete type.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class UserServiceImpl implements UserService {

  private static final String REQUIRED_ACTION_VERIFY_EMAIL = "VERIFY_EMAIL";
  private static final String REQUIRED_ACTION_UPDATE_PASSWORD = "UPDATE_PASSWORD";
  private static final int MAX_DIRECTORY_PAGE_SIZE = 100;
  private static final Set<String> DIRECTORY_SORTABLE_FIELDS = Set.of("updatedAt", "firstName", "lastName");

  private final CoreTenantQueryClient tenantQueryClient;
  private final CoreEnterpriseQueryClient enterpriseQueryClient;
  private final TenantKeycloakService tenantKeycloakService;
  private final UserKeycloakService userKeycloakService;
  private final UserRepository userRepository;
  private final RoleRepository roleRepository;
  private final UserRoleRepository userRoleRepository;
  private final ACLService aclService;

  @Override
  public UserDetailResponse getById(String userId) {
    UserEntity user =
        userRepository
            .findById(new ObjectId(userId))
            .orElseThrow(() -> new IllegalArgumentException("User not found: " + userId));

    List<UserTenantRoleAssignmentResponse> tenantAssignments =
        userRoleRepository.findAllByUserId(user.getId()).stream().map(this::toTenantAssignmentResponse).toList();

    return UserDetailResponse.builder()
        .id(user.getIdAsString())
        .username(user.getUsername())
        .email(user.getEmail())
        .firstName(user.getFirstName())
        .lastName(user.getLastName())
        .userCategoryCode(user.getUserCategory() != null ? user.getUserCategory().getUserCategoryCode() : null)
        .tenantAssignments(tenantAssignments)
        .build();
  }

  @Override
  public UserResponse createUser(UserCreateRequest request) {
    UserCategoryEnum userCategory =
        request.getUserCategoryCode() != null ? request.getUserCategoryCode() : UserCategoryEnum.CUSTOMER;

    UserEntity user =
        UserEntity.builder()
            .username(request.getUsername())
            .email(request.getEmail())
            .firstName(request.getFirstName())
            .lastName(request.getLastName())
            .userCategory(
                UserCategory.builder()
                    .userCategoryCode(userCategory.getCode())
                    .userCategoryDescription(userCategory.getDescription())
                    .build())
            .build();
    userRepository.save(user);

    List<PartyToPartyRelationship> relations = new ArrayList<>();
    List<TenantAssignmentResponse> assignmentResponses = new ArrayList<>();
    Set<String> seenTenantIds = new HashSet<>();
    Set<String> seenEnterpriseIds = new HashSet<>();

    for (int i = 0; i < request.getTenantAssignments().size(); i++) {
      TenantAssignmentRequest assignment = request.getTenantAssignments().get(i);
      boolean isPrimary = i == 0;

      // A repeated tenantId in the same request would otherwise add a
      // duplicate PartyToPartyRelationship (and a duplicate
      // TenantAssignmentResponse entry) for the same tenant.
      if (!seenTenantIds.add(assignment.getTenantId())) {
        continue;
      }

      TenantResponse tenant = tenantQueryClient.getById(assignment.getTenantId());

      RelationshipTypeEnum relationshipType =
          assignment.getRelationshipTypeCode() != null ? assignment.getRelationshipTypeCode() : RelationshipTypeEnum.TENANT;

      String externalLoginId = null;
      if (isPrimary) {
        // Mirror into the primary tenant's realm only — this user's one and
        // only Keycloak identity. Every other assignment below stays a pure
        // authorization record with no Keycloak login of its own.
        RealmResource realmResource = tenantKeycloakService.realm(tenant.getRealm());
        externalLoginId = userKeycloakService.createUser(realmResource, buildKeycloakUser(user, tenant.getId()));
        // Email delivery (e.g. unconfigured/misconfigured SMTP) is a
        // separate concern from account creation — don't fail the whole
        // request just because the welcome/verify-email couldn't be sent.
        try {
          userKeycloakService.sendVerifyEmail(realmResource, externalLoginId);
        } catch (RuntimeException ex) {
          log.warn("Failed to send verify email for Keycloak user {}: {}", externalLoginId, ex.getMessage());
        }
        user.setExternalLoginId(externalLoginId);
      }

      relations.add(buildRelation(tenant, relationshipType));

      // ENTERPRISE/REGIONAL_ENTERPRISE tenants carry an enterpriseId (see
      // TenantServiceImpl.onboardTenant) — a user assigned to one of these
      // also gets a direct PartyToPartyRelationship to that enterprise,
      // discriminated by RelationshipTypeEnum.ENTERPRISE. Deduped by
      // enterprise id so multiple tenant assignments under the same
      // enterprise don't produce duplicate relations.
      if (tenant.getEnterpriseId() != null && seenEnterpriseIds.add(tenant.getEnterpriseId())) {
        relations.add(buildEnterpriseRelation(enterpriseQueryClient.getById(tenant.getEnterpriseId())));
      }

      List<String> effectiveRoleIds =
          assignment.getRoleIds() != null ? new ArrayList<>(assignment.getRoleIds()) : new ArrayList<>();
      if (userCategory == UserCategoryEnum.CUSTOMER) {
        effectiveRoleIds.add(customerRoleId());
      }
      List<String> roleCodes =
          effectiveRoleIds.isEmpty()
              ? List.of()
              : resolveRoles(user.getId(), new ObjectId(tenant.getId()), effectiveRoleIds);

      assignmentResponses.add(
          TenantAssignmentResponse.builder()
              .tenantId(tenant.getId())
              .relationshipTypeCode(relationshipType.getCode())
              .externalLoginId(externalLoginId)
              .roleCodes(roleCodes)
              .build());
    }

    user.setPartyRelationships(relations);
    userRepository.save(user);

    return UserResponse.builder()
        .userId(user.getIdAsString())
        .username(user.getUsername())
        .email(user.getEmail())
        .userCategoryCode(userCategory.getCode())
        .tenantAssignments(assignmentResponses)
        .build();
  }

  /** Same building blocks as createUser, written into the sale's transaction; the Keycloak account comes later. */
  @Override
  public void createCustomer(MongoOperations session, CustomerIdentityDtos.NewCustomer request) {
    TenantResponse tenant = tenantQueryClient.getById(request.tenantId());
    Role role = customerRole();

    CustomerUser user = new CustomerUser();
    user.setId(new ObjectId(request.id()));
    user.setUsername(request.email());
    user.setEmail(request.email());
    user.setFirstName(request.firstName());
    user.setLastName(request.lastName());
    user.setUserCategory(UserCategory.builder()
        .userCategoryCode(UserCategoryEnum.CUSTOMER.getCode())
        .userCategoryDescription(UserCategoryEnum.CUSTOMER.getDescription())
        .build());
    user.setCustomerProfileRevision(0L);
    List<PartyToPartyRelationship> relations = new ArrayList<>();
    relations.add(buildRelation(tenant, RelationshipTypeEnum.TENANT));
    if (tenant.getEnterpriseId() != null) {
      relations.add(buildEnterpriseRelation(enterpriseQueryClient.getById(tenant.getEnterpriseId())));
    }
    user.setPartyRelationships(relations);

    session.insert(user);
    session.insert(UserRole.builder()
        .userId(user.getId())
        .tenantId(new ObjectId(tenant.getId()))
        .roles(new ArrayList<>(List.of(embeddedRole(role))))
        .build());
  }

  @Override
  public void provisionCustomerLogin(String customerId) {
    UserEntity user =
        userRepository
            .findById(new ObjectId(customerId))
            .orElseThrow(() -> new IllegalArgumentException("User not found: " + customerId));
    String tenantId =
        user.getPartyRelationships().stream()
            .filter(relation -> RelationshipTypeEnum.TENANT.getCode().equals(relation.getRelationshipTypeCode()))
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("Customer has no Tenant: " + customerId))
            .getToPartyId()
            .toHexString();
    RealmResource realmResource = tenantKeycloakService.realm(tenantQueryClient.getById(tenantId).getRealm());
    if (user.getExternalLoginId() == null) {
      user.setExternalLoginId(customerLoginId(realmResource, user, tenantId));
      userRepository.save(user);
    }
    // Unlike createUser, a failed email is not swallowed: the invitation queue retries it.
    userKeycloakService.sendVerifyEmail(realmResource, user.getExternalLoginId());
  }

  /** Links an existing account only when this system made it for the Customer or its email is already verified. */
  private String customerLoginId(RealmResource realmResource, UserEntity user, String tenantId) {
    List<UserRepresentation> existing = realmResource.users().searchByEmail(user.getEmail(), true);
    if (existing.isEmpty()) {
      return userKeycloakService.createUser(realmResource, buildKeycloakUser(user, tenantId));
    }
    UserRepresentation account = existing.get(0);
    boolean ours = account.getAttributes() != null
        && account.getAttributes().getOrDefault("userId", List.of()).contains(user.getIdAsString());
    if (!ours && !Boolean.TRUE.equals(account.isEmailVerified())) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, "Email already belongs to another login account");
    }
    return account.getId();
  }

  /**
   * Grants an already-existing user roles across one or more tenants in one
   * call. Never creates a UserEntity, never touches Keycloak (the user
   * already has their one Keycloak identity from original creation — same
   * model as createUser's non-primary assignments). Per tenant: if the user
   * already has a PartyToPartyRelationship to it, that's left as-is (not
   * duplicated); roleIds REPLACE that tenant's UserRole roles entirely (see
   * resolveRoles) — the frontend sends the user's whole desired role set
   * each time, not just new additions, so this is a sync, not a merge.
   * Also mirrors createUser's ENTERPRISE-relation rule: if the tenant has an
   * enterpriseId (ENTERPRISE/REGIONAL_ENTERPRISE), the user gets a direct
   * PartyToPartyRelationship to that enterprise too, deduped against their
   * existing relations.
   *
   * tenantAssignments is ALSO treated as the user's whole desired set of
   * tenant MEMBERSHIPS, not just this call's additions — see
   * revokeAssignmentsNoLongerRequested: any tenant the user previously held
   * a UserRole on that's missing from this call is revoked entirely (its
   * UserRole document deleted, its TENANT-coded relation removed).
   */
  @Override
  public AssignTenantRolesResponse assignTenantRoles(String userId, AssignTenantRolesRequest request) {
    UserEntity user =
        userRepository
            .findById(new ObjectId(userId))
            .orElseThrow(() -> new IllegalArgumentException("User not found: " + userId));

    List<PartyToPartyRelationship> relations = new ArrayList<>(user.getPartyRelationships());
    List<TenantRoleAssignmentResult> results = new ArrayList<>();
    Set<ObjectId> requestedTenantIds =
        request.getTenantAssignments().stream()
            .map(assignment -> new ObjectId(assignment.getTenantId()))
            .collect(Collectors.toSet());

    for (TenantRoleAssignmentRequest assignment : request.getTenantAssignments()) {
      TenantResponse tenant = tenantQueryClient.getById(assignment.getTenantId());

      RelationshipTypeEnum relationshipType =
          assignment.getRelationshipTypeCode() != null ? assignment.getRelationshipTypeCode() : RelationshipTypeEnum.TENANT;

      boolean alreadyAssigned =
          relations.stream().anyMatch(relation -> tenant.getId().equals(relation.getToPartyId().toHexString()));
      if (!alreadyAssigned) {
        relations.add(buildRelation(tenant, relationshipType));
      }

      // Same ENTERPRISE-relation rule as createUser: a tenant with an
      // enterpriseId (ENTERPRISE/REGIONAL_ENTERPRISE) also grants the user a
      // direct PartyToPartyRelationship to that enterprise. Checked against
      // the user's full relation list (not just this call's additions) so a
      // user already linked to the enterprise from an earlier call/tenant
      // doesn't get a duplicate.
      if (tenant.getEnterpriseId() != null) {
        boolean alreadyLinkedToEnterprise =
            relations.stream()
                .anyMatch(relation -> tenant.getEnterpriseId().equals(relation.getToPartyId().toHexString()));
        if (!alreadyLinkedToEnterprise) {
          relations.add(buildEnterpriseRelation(enterpriseQueryClient.getById(tenant.getEnterpriseId())));
        }
      }

      List<String> roleCodes = resolveRoles(user.getId(), new ObjectId(tenant.getId()), assignment.getRoleIds());
      results.add(
          TenantRoleAssignmentResult.builder()
              .tenantId(tenant.getId())
              .relationshipTypeCode(relationshipType.getCode())
              .roleCodes(roleCodes)
              .build());
    }

    revokeAssignmentsNoLongerRequested(user.getId(), relations, requestedTenantIds);

    user.setPartyRelationships(relations);
    userRepository.save(user);

    return AssignTenantRolesResponse.builder().userId(userId).assignments(results).build();
  }

  /**
   * Any tenant the user previously held a UserRole on that's NOT in
   * requestedTenantIds is revoked: its UserRole document is deleted and its
   * TENANT-coded PartyToPartyRelationship is removed from `relations`
   * in-place. The user's ENTERPRISE relation (if any) is deliberately left
   * alone even if its last covering tenant is revoked here — several
   * tenants can share one enterprise, and there's no cheap way to confirm
   * no other still-held tenant still needs it, so a stray leftover
   * ENTERPRISE relation is the safer failure mode than wrongly stripping
   * access.
   */
  private void revokeAssignmentsNoLongerRequested(
      ObjectId userId, List<PartyToPartyRelationship> relations, Set<ObjectId> requestedTenantIds) {
    List<ObjectId> tenantIdsToRevoke =
        userRoleRepository.findAllByUserId(userId).stream()
            .map(UserRole::getTenantId)
            .filter(tenantId -> !requestedTenantIds.contains(tenantId))
            .toList();

    for (ObjectId tenantId : tenantIdsToRevoke) {
      userRoleRepository.deleteByUserIdAndTenantId(userId, tenantId);
      relations.removeIf(
          relation ->
              RelationshipTypeEnum.TENANT.getCode().equals(relation.getRelationshipTypeCode())
                  && tenantId.equals(relation.getToPartyId()));
    }
  }

  /** Tenants the user has a direct TENANT relationship to (never ENTERPRISE). */
  @Override
  public List<EligibleTenantResponse> getEligibleTenants(String userId) {
    UserEntity user =
        userRepository
            .findById(new ObjectId(userId))
            .orElseThrow(() -> new IllegalArgumentException("User not found: " + userId));

    return user.getPartyRelationships().stream()
        .filter(relation -> RelationshipTypeEnum.TENANT.getCode().equals(relation.getRelationshipTypeCode()))
        .map(relation -> tenantQueryClient.getById(relation.getToPartyId().toHexString()))
        .map(
            tenant ->
                EligibleTenantResponse.builder()
                    .tenantId(tenant.getId())
                    .tenantName(tenant.getTenantName())
                    .tenantCode(tenant.getRealm())
                    .domainUrl(tenant.getDomainUrl())
                    .build())
        .toList();
  }

  @Override
  public PageResponse<UserDirectoryResponse> listUserDirectory(int page, int size, String sort, String search) {
    RoleLevel level = aclService.getMaxLevel();
    boolean unrestricted = level == RoleLevel.SYSTEM;
    if (!unrestricted
        && level != RoleLevel.ENTERPRISE
        && level != RoleLevel.MASTER_TENANT
        && level != RoleLevel.TENANT) {
      throw new ForbiddenException("Caller's role level does not grant access to the user directory");
    }

    List<ObjectId> scopedTenantIds = unrestricted ? List.of() : resolveScopedTenantIds(level);
    Pageable pageable = PageRequest.of(page, Math.min(Math.max(size, 1), MAX_DIRECTORY_PAGE_SIZE), resolveDirectorySort(sort));
    Page<UserEntity> result = userRepository.findDirectory(scopedTenantIds, unrestricted, search, pageable);

    return PageResponse.<UserDirectoryResponse>builder()
        .content(result.getContent().stream().map(this::toDirectoryResponse).toList())
        .page(result.getNumber())
        .size(result.getSize())
        .totalElements(result.getTotalElements())
        .totalPages(result.getTotalPages())
        .build();
  }

  /**
   * TENANT-level never queries the tenant module at all — its scope is
   * always just its own tenant id, since a sub-tenant can never have
   * further sub-tenants of its own (same reasoning as TenantServiceImpl.
   * findMasterTenant). ENTERPRISE/MASTER_TENANT delegate to
   * CoreTenantQueryClient.getScopedTenantIds for the full self+sub-tenants
   * set.
   */
  private List<ObjectId> resolveScopedTenantIds(RoleLevel level) {
    ObjectId callerTenantId = AuthenticationContext.getTenantId();
    if (level == RoleLevel.TENANT) {
      return List.of(callerTenantId);
    }
    return tenantQueryClient.getScopedTenantIds(callerTenantId.toHexString()).stream().map(ObjectId::new).toList();
  }

  private Sort resolveDirectorySort(String sort) {
    if (sort == null || sort.isBlank()) {
      return Sort.by(Sort.Direction.DESC, "updatedAt");
    }

    String[] parts = sort.split(",", 2);
    String field = parts[0].trim();
    if (!DIRECTORY_SORTABLE_FIELDS.contains(field)) {
      throw new BadRequestException("Unsupported sort field: " + field);
    }

    Sort.Direction direction =
        parts.length > 1 && parts[1].trim().equalsIgnoreCase("asc") ? Sort.Direction.ASC : Sort.Direction.DESC;
    return Sort.by(direction, field);
  }

  /** relationship: the first TENANT-coded relation found — null if the user has none (e.g. a pure CUSTOMER). */
  private UserDirectoryResponse toDirectoryResponse(UserEntity user) {
    String relationship =
        user.getPartyRelationships().stream()
            .filter(relation -> RelationshipTypeEnum.TENANT.getCode().equals(relation.getRelationshipTypeCode()))
            .map(PartyToPartyRelationship::getRelationshipTypeCode)
            .findFirst()
            .orElse(null);

    return UserDirectoryResponse.builder()
        .id(user.getIdAsString())
        .firstName(user.getFirstName())
        .lastName(user.getLastName())
        .email(user.getEmail())
        .relationship(relationship)
        .build();
  }

  private UserTenantRoleAssignmentResponse toTenantAssignmentResponse(UserRole userRole) {
    TenantResponse tenant = tenantQueryClient.getById(userRole.getTenantId().toHexString());
    List<RoleSummaryResponse> roles =
        userRole.getRoles().stream()
            .map(
                role ->
                    RoleSummaryResponse.builder()
                        .id(role.getId().toHexString())
                        .code(role.getCode())
                        .name(role.getName())
                        .build())
            .toList();

    return UserTenantRoleAssignmentResponse.builder()
        .tenantId(tenant.getId())
        .tenantName(tenant.getTenantName())
        .roles(roles)
        .build();
  }

  /**
   * REPLACES the (userId, tenantId) UserRole's roles with exactly what
   * roleIds resolves to — not an additive merge. The frontend sends the
   * user's whole desired role set for this tenant every time (already-held
   * roles and new ones together), so additive merging would make a role
   * impossible to ever remove via this endpoint. Deduped by the fetched
   * Role's canonical id string, so a repeated roleId in the request
   * collapses to one entry rather than producing a duplicate.
   */
  /** Every Customer account must carry the "CUSTOMER" role, regardless of what roleIds the caller passed. */
  private String customerRoleId() {
    return customerRole().getId().toHexString();
  }

  private Role customerRole() {
    return roleRepository
        .findByCode("CUSTOMER")
        .orElseThrow(() -> new IllegalStateException("Role not found: CUSTOMER"));
  }

  private UserRole.EmbeddedRole embeddedRole(Role role) {
    return UserRole.EmbeddedRole.builder()
        .id(role.getId())
        .code(role.getCode())
        .name(role.getName())
        .roleType(role.getRoleType())
        .build();
  }

  private List<String> resolveRoles(ObjectId userId, ObjectId tenantId, List<String> roleIds) {
    UserRole userRole =
        userRoleRepository
            .findByUserIdAndTenantId(userId, tenantId)
            .orElseGet(() -> UserRole.builder().userId(userId).tenantId(tenantId).build());

    Map<String, UserRole.EmbeddedRole> rolesById = new LinkedHashMap<>();
    for (String roleId : roleIds) {
      Role role =
          roleRepository
              .findById(new ObjectId(roleId))
              .orElseThrow(() -> new IllegalArgumentException("Role not found: " + roleId));
      rolesById.put(role.getId().toHexString(), embeddedRole(role));
    }
    userRole.setRoles(new ArrayList<>(rolesById.values()));
    userRoleRepository.save(userRole);

    return userRole.getRoles().stream().map(UserRole.EmbeddedRole::getCode).toList();
  }

  private PartyToPartyRelationship buildRelation(TenantResponse tenant, RelationshipTypeEnum relationshipType) {
    return PartyToPartyRelationship.builder()
        .toPartyId(new ObjectId(tenant.getId()))
        .relationshipTypeCode(relationshipType.getCode())
        .relationshipReferenceName(tenant.getTenantName())
        .build();
  }

  private PartyToPartyRelationship buildEnterpriseRelation(EnterpriseResponse enterprise) {
    return PartyToPartyRelationship.builder()
        .toPartyId(new ObjectId(enterprise.getEnterpriseId()))
        .relationshipTypeCode(RelationshipTypeEnum.ENTERPRISE.getCode())
        .relationshipTypeDecription(RelationshipTypeEnum.ENTERPRISE.getDescription())
        .relationshipReferenceName(enterprise.getEnterpriseCompanyName())
        .build();
  }

  private UserRepresentation buildKeycloakUser(UserEntity user, String tenantId) {
    UserRepresentation representation = new UserRepresentation();
    representation.setUsername(user.getUsername());
    representation.setEmail(user.getEmail());
    representation.setEmailVerified(false);
    representation.setFirstName(user.getFirstName());
    representation.setLastName(user.getLastName());
    representation.setEnabled(true);
    representation.setRequiredActions(List.of(REQUIRED_ACTION_VERIFY_EMAIL, REQUIRED_ACTION_UPDATE_PASSWORD));

    Map<String, List<String>> attributes = new LinkedHashMap<>();
    attributes.put("userId", List.of(user.getIdAsString()));
    attributes.put("tenantId", List.of(tenantId));
    representation.setAttributes(attributes);

    return representation;
  }
}
