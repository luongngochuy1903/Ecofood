package com.ecofood.app.userACL.security;

import com.ecofood.app.config.ForbiddenException;
import com.ecofood.app.userACL.entity.Role;
import com.ecofood.app.userACL.entity.UserRole;
import com.ecofood.app.userACL.repository.RoleRepository;
import com.ecofood.app.userACL.repository.UserRepository;
import com.ecofood.app.userACL.repository.UserRoleRepository;
import com.ecofood.core.client.CoreTenantQueryClient;
import com.ecofood.core.dto.AssignTenantRolesRequest;
import com.ecofood.core.dto.UserCreateRequest;
import com.ecofood.core.entity.RoleLevel;
import com.ecofood.core.security.AuthenticationContext;
import com.ecofood.core.service.ACLService;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.bson.types.ObjectId;
import org.springframework.stereotype.Service;

/**
 * Access rules of the userACL module. Permission codes are
 * resource.action.scope: ".any" is the whole platform and only counts for the
 * SYSTEM level; ".party" is the caller's own tenant and its sub-tenants.
 * Checked in the controllers, because UserService.createUser is also called
 * internally (tenant onboarding, external customer creation).
 */
@Service
@RequiredArgsConstructor
public class UserAclAccess {

  private static final Set<String> ADMIN_ROLES =
      Set.of("ECO_ADMIN", "ENTERPRISE_ADMIN", "MASTER_ADMIN", "TENANT_ADMIN");
  private static final Set<RoleLevel> PARTY_LEVELS =
      Set.of(RoleLevel.SYSTEM, RoleLevel.ENTERPRISE, RoleLevel.MASTER_TENANT, RoleLevel.TENANT);
  private static final String PLATFORM_ROLE_PREFIX = "ECO_";

  private final ACLService aclService;
  private final CoreTenantQueryClient tenantQueryClient;
  private final UserRoleRepository userRoleRepository;
  private final RoleRepository roleRepository;
  private final UserRepository userRepository;

  /** For the platform-wide catalog (roles, permissions, groups), which only has ".any" permissions. */
  public void requireAny(String permission) {
    if (aclService.getMaxLevel() != RoleLevel.SYSTEM || !hasPermission(permission)) {
      throw new ForbiddenException("Missing " + permission + " permission");
    }
  }

  /** For reading the platform-wide catalog that only ECO manages (permissions, groups). */
  public void requirePlatform() {
    if (aclService.getMaxLevel() != RoleLevel.SYSTEM) {
      throw new ForbiddenException("Only the platform (ECO) may read this");
    }
  }

  /** For reference data staff screens need (roles): tenant staff at any level, never a Customer. */
  public void requireStaff() {
    if (!PARTY_LEVELS.contains(aclService.getMaxLevel())) {
      throw new ForbiddenException("Only tenant staff may read this");
    }
  }

  /** Everyone may read themselves; otherwise the user must belong to a tenant inside the caller's scope. */
  public void requireCanViewUser(String userId) {
    if (AuthenticationContext.getUserId().toHexString().equals(userId)) {
      return;
    }
    RoleLevel level = aclService.getMaxLevel();
    if (level == RoleLevel.SYSTEM) {
      return;
    }
    if (!PARTY_LEVELS.contains(level)) {
      throw new ForbiddenException("Caller is not allowed to view this user");
    }
    var user = userRepository.findById(new ObjectId(userId)).orElse(null);
    if (user == null) {
      return; // the service answers 404
    }
    var tenantIds = new HashSet<String>();
    userRoleRepository.findAllByUserId(user.getId())
        .forEach(userRole -> tenantIds.add(userRole.getTenantId().toHexString()));
    if (user.getPartyRelationships() != null) {
      user.getPartyRelationships().stream()
          .filter(relation -> relation.getToPartyId() != null)
          .forEach(relation -> tenantIds.add(relation.getToPartyId().toHexString()));
    }
    if (Collections.disjoint(partyScope(level), tenantIds)) {
      throw new ForbiddenException("Caller is not allowed to view this user");
    }
  }

  public void requireCanCreateUser(UserCreateRequest request) {
    var assignments = request.getTenantAssignments();
    RoleLevel level = requireScope("user.create", assignments.stream().map(a -> a.getTenantId()).toList());
    requireGrantable(
        level,
        assignments.stream().flatMap(a -> a.getRoleIds() == null ? Stream.<String>empty() : a.getRoleIds().stream()).toList());
  }

  /**
   * Assigning roles also revokes every tenant missing from the request (see
   * UserService.assignTenantRoles), so the user's current tenants must be inside
   * the caller's scope too, not only the requested ones.
   */
  public void requireCanAssignRoles(String userId, AssignTenantRolesRequest request) {
    var assignments = request.getTenantAssignments();
    var current = userRoleRepository.findAllByUserId(new ObjectId(userId));
    var tenantIds = new HashSet<>(assignments.stream().map(a -> a.getTenantId()).toList());
    current.forEach(userRole -> tenantIds.add(userRole.getTenantId().toHexString()));
    RoleLevel level = requireScope("user.update", tenantIds);
    if (!isAdmin()
        && current.stream()
            .filter(userRole -> userRole.getRoles() != null)
            .flatMap(userRole -> userRole.getRoles().stream())
            .map(UserRole.EmbeddedRole::getCode)
            .filter(Objects::nonNull)
            .anyMatch(ADMIN_ROLES::contains)) {
      throw new ForbiddenException("Only an admin may change the roles of an admin");
    }
    requireGrantable(
        level,
        assignments.stream().flatMap(a -> a.getRoleIds() == null ? Stream.<String>empty() : a.getRoleIds().stream()).toList());
  }

  private RoleLevel requireScope(String action, Collection<String> tenantIds) {
    RoleLevel level = aclService.getMaxLevel();
    if (level == RoleLevel.SYSTEM && hasPermission(action + ".any")) {
      return level;
    }
    if (!PARTY_LEVELS.contains(level) || !hasPermission(action + ".party")) {
      throw new ForbiddenException("Missing " + action + ".party permission");
    }
    if (!partyScope(level).containsAll(tenantIds)) {
      throw new ForbiddenException("Tenant is outside caller scope");
    }
    return level;
  }

  /** Same scope as the user directory: TENANT is its own tenant only. */
  private Collection<String> partyScope(RoleLevel level) {
    String callerTenantId = AuthenticationContext.getTenantId().toHexString();
    return level == RoleLevel.TENANT ? List.of(callerTenantId) : tenantQueryClient.getScopedTenantIds(callerTenantId);
  }

  /** Nobody may grant more than they are: ECO roles stay with ECO, admin roles with admins. */
  private void requireGrantable(RoleLevel level, List<String> roleIds) {
    boolean admin = isAdmin();
    if (level == RoleLevel.SYSTEM && admin) {
      return;
    }
    List<String> codes =
        roleIds.stream()
            .filter(Objects::nonNull)
            .filter(ObjectId::isValid)
            .map(id -> roleRepository.findById(new ObjectId(id)).map(Role::getCode).orElse(null))
            .filter(Objects::nonNull)
            .toList();
    if (level != RoleLevel.SYSTEM && codes.stream().anyMatch(code -> code.startsWith(PLATFORM_ROLE_PREFIX))) {
      throw new ForbiddenException("Only the platform (ECO) may grant ECO roles");
    }
    if (!admin && codes.stream().anyMatch(ADMIN_ROLES::contains)) {
      throw new ForbiddenException("Only an admin may grant admin roles");
    }
  }

  private static boolean isAdmin() {
    List<String> roles = AuthenticationContext.getRoles();
    return roles != null && roles.stream().anyMatch(ADMIN_ROLES::contains);
  }

  private static boolean hasPermission(String permission) {
    List<String> permissions = AuthenticationContext.getPermissions();
    return permissions != null && permissions.contains(permission);
  }
}
