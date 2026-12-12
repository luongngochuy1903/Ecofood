package com.ecofood.app.userACL.security;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.ecofood.app.config.ForbiddenException;
import com.ecofood.app.userACL.entity.Role;
import com.ecofood.app.userACL.entity.UserEntity;
import com.ecofood.app.userACL.entity.UserRole;
import com.ecofood.app.userACL.repository.RoleRepository;
import com.ecofood.app.userACL.repository.UserRepository;
import com.ecofood.app.userACL.repository.UserRoleRepository;
import com.ecofood.core.client.CoreTenantQueryClient;
import com.ecofood.core.dto.AssignTenantRolesRequest;
import com.ecofood.core.dto.TenantRoleAssignmentRequest;
import com.ecofood.core.entity.RoleLevel;
import com.ecofood.core.security.AuthenticationContext;
import com.ecofood.core.service.ACLService;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import java.util.List;
import java.util.Optional;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class UserAclAccessTest {

  private static final String SECRET =
      java.util.Base64.getEncoder().encodeToString("unit-test-only-hmac-secret-0123456789".getBytes());

  private final ACLService acl = mock(ACLService.class);
  private final CoreTenantQueryClient tenants = mock(CoreTenantQueryClient.class);
  private final UserRoleRepository userRoles = mock(UserRoleRepository.class);
  private final RoleRepository roles = mock(RoleRepository.class);
  private final UserRepository users = mock(UserRepository.class);
  private final UserAclAccess access = new UserAclAccess(acl, tenants, userRoles, roles, users);

  private final String ownTenant = new ObjectId().toHexString();
  private final String subTenant = new ObjectId().toHexString();
  private final String otherTenant = new ObjectId().toHexString();
  private final String userId = new ObjectId().toHexString();
  private final String callerId = new ObjectId().toHexString();

  @AfterEach
  void unload() {
    AuthenticationContext.unload();
  }

  private void signIn(RoleLevel level, String role, String... permissions) {
    when(acl.getMaxLevel()).thenReturn(level);
    AuthenticationContext.setToken(
        Jwts.builder()
            .subject(callerId)
            .claim("tenantId", ownTenant)
            .claim("roles", List.of(role))
            .claim("permissions", List.of(permissions))
            .signWith(Keys.hmacShaKeyFor(Decoders.BASE64.decode(SECRET)))
            .compact());
    AuthenticationContext.setSecret(SECRET);
  }

  private AssignTenantRolesRequest assign(String tenantId, String... roleIds) {
    TenantRoleAssignmentRequest assignment = new TenantRoleAssignmentRequest();
    assignment.setTenantId(tenantId);
    assignment.setRoleIds(List.of(roleIds));
    AssignTenantRolesRequest request = new AssignTenantRolesRequest();
    request.setTenantAssignments(List.of(assignment));
    return request;
  }

  private String role(String code) {
    ObjectId roleId = new ObjectId();
    when(roles.findById(roleId)).thenReturn(Optional.of(Role.builder().code(code).build()));
    return roleId.toHexString();
  }

  @Test
  void customersMayNotReadStaffReferenceData() {
    signIn(RoleLevel.CUSTOMER, "CUSTOMER");
    assertThatThrownBy(() -> access.requireStaff()).isInstanceOf(ForbiddenException.class);
    assertThatThrownBy(() -> access.requirePlatform()).isInstanceOf(ForbiddenException.class);

    signIn(RoleLevel.TENANT, "TENANT_ADMIN");
    assertThatCode(() -> access.requireStaff()).doesNotThrowAnyException();
    assertThatThrownBy(() -> access.requirePlatform()).isInstanceOf(ForbiddenException.class);

    signIn(RoleLevel.SYSTEM, "ECO_ADMIN");
    assertThatCode(() -> access.requirePlatform()).doesNotThrowAnyException();
  }

  @Test
  void anyPermissionOnlyCountsAtSystemLevel() {
    signIn(RoleLevel.TENANT, "TENANT_ADMIN", "role.create.any");
    assertThatThrownBy(() -> access.requireAny("role.create.any")).isInstanceOf(ForbiddenException.class);

    signIn(RoleLevel.SYSTEM, "ECO_ADMIN", "role.create.any");
    assertThatCode(() -> access.requireAny("role.create.any")).doesNotThrowAnyException();
  }

  @Test
  void systemLevelWithoutThePermissionIsRejected() {
    signIn(RoleLevel.SYSTEM, "ECO_DASHBOARD_MANAGER", "dashboard.read.party");

    assertThatThrownBy(() -> access.requireAny("role.create.any")).isInstanceOf(ForbiddenException.class);
    assertThatThrownBy(() -> access.requireCanAssignRoles(userId, assign(ownTenant)))
        .isInstanceOf(ForbiddenException.class);
  }

  @Test
  void anyPermissionReachesEveryTenant() {
    signIn(RoleLevel.SYSTEM, "ECO_ADMIN", "user.update.any");

    assertThatCode(() -> access.requireCanAssignRoles(userId, assign(otherTenant))).doesNotThrowAnyException();
  }

  @Test
  void partyPermissionReachesOwnTenantAndSubTenantsOnly() {
    signIn(RoleLevel.ENTERPRISE, "ENTERPRISE_ADMIN", "user.update.party");
    when(tenants.getScopedTenantIds(ownTenant)).thenReturn(List.of(ownTenant, subTenant));

    assertThatCode(() -> access.requireCanAssignRoles(userId, assign(subTenant))).doesNotThrowAnyException();
    assertThatThrownBy(() -> access.requireCanAssignRoles(userId, assign(otherTenant)))
        .isInstanceOf(ForbiddenException.class);
  }

  @Test
  void cannotRevokeATenantOutsideScope() {
    signIn(RoleLevel.TENANT, "TENANT_ADMIN", "user.update.party");
    when(userRoles.findAllByUserId(new ObjectId(userId)))
        .thenReturn(List.of(UserRole.builder().userId(new ObjectId(userId)).tenantId(new ObjectId(otherTenant)).build()));

    assertThatThrownBy(() -> access.requireCanAssignRoles(userId, assign(ownTenant)))
        .isInstanceOf(ForbiddenException.class);
  }

  @Test
  void tenantAdminCannotGrantAnEcoRole() {
    signIn(RoleLevel.TENANT, "TENANT_ADMIN", "user.update.party");
    String ecoRole = role("ECO_ADMIN");

    assertThatThrownBy(() -> access.requireCanAssignRoles(userId, assign(ownTenant, ecoRole)))
        .isInstanceOf(ForbiddenException.class);
  }

  @Test
  void nonAdminCannotGrantAnAdminRole() {
    signIn(RoleLevel.TENANT, "TENANT_PARTNERSHIP_MANAGER", "user.update.party");
    String adminRole = role("TENANT_ADMIN");

    assertThatThrownBy(() -> access.requireCanAssignRoles(userId, assign(ownTenant, adminRole)))
        .isInstanceOf(ForbiddenException.class);
  }

  @Test
  void everyoneMayViewThemselves() {
    signIn(RoleLevel.CUSTOMER, "CUSTOMER");

    assertThatCode(() -> access.requireCanViewUser(callerId)).doesNotThrowAnyException();
    assertThatThrownBy(() -> access.requireCanViewUser(userId)).isInstanceOf(ForbiddenException.class);
  }

  @Test
  void viewsOnlyUsersOfTenantsInScope() {
    signIn(RoleLevel.TENANT, "TENANT_ADMIN");
    UserEntity user = UserEntity.builder().build();
    user.setId(new ObjectId(userId));
    when(users.findById(new ObjectId(userId))).thenReturn(Optional.of(user));
    when(userRoles.findAllByUserId(new ObjectId(userId)))
        .thenReturn(List.of(UserRole.builder().tenantId(new ObjectId(otherTenant)).build()))
        .thenReturn(List.of(UserRole.builder().tenantId(new ObjectId(ownTenant)).build()));

    assertThatThrownBy(() -> access.requireCanViewUser(userId)).isInstanceOf(ForbiddenException.class);
    assertThatCode(() -> access.requireCanViewUser(userId)).doesNotThrowAnyException();
  }

  @Test
  void nonAdminCannotChangeAnAdminsRoles() {
    signIn(RoleLevel.TENANT, "TENANT_PARTNERSHIP_MANAGER", "user.update.party");
    when(userRoles.findAllByUserId(new ObjectId(userId)))
        .thenReturn(
            List.of(
                UserRole.builder()
                    .userId(new ObjectId(userId))
                    .tenantId(new ObjectId(ownTenant))
                    .roles(List.of(UserRole.EmbeddedRole.builder().code("TENANT_ADMIN").build()))
                    .build()));

    assertThatThrownBy(() -> access.requireCanAssignRoles(userId, assign(ownTenant)))
        .isInstanceOf(ForbiddenException.class);
  }
}
