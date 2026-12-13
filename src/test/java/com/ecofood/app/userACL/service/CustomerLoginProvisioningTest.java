package com.ecofood.app.userACL.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.ecofood.app.tenant.service.TenantKeycloakService;
import com.ecofood.app.userACL.entity.PartyToPartyRelationship;
import com.ecofood.app.userACL.entity.UserEntity;
import com.ecofood.app.userACL.repository.RoleRepository;
import com.ecofood.app.userACL.repository.UserRepository;
import com.ecofood.app.userACL.repository.UserRoleRepository;
import com.ecofood.core.client.CoreEnterpriseQueryClient;
import com.ecofood.core.client.CoreTenantQueryClient;
import com.ecofood.core.dto.TenantResponse;
import com.ecofood.core.service.ACLService;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.admin.client.resource.UsersResource;
import org.keycloak.representations.idm.UserRepresentation;
import org.springframework.web.server.ResponseStatusException;

class CustomerLoginProvisioningTest {
  private final CoreTenantQueryClient tenants = mock(CoreTenantQueryClient.class);
  private final TenantKeycloakService keycloak = mock(TenantKeycloakService.class);
  private final UserKeycloakService keycloakUsers = mock(UserKeycloakService.class);
  private final UserRepository repository = mock(UserRepository.class);
  private final RealmResource realm = mock(RealmResource.class);
  private final UsersResource accounts = mock(UsersResource.class);
  private final UserServiceImpl service = new UserServiceImpl(tenants, mock(CoreEnterpriseQueryClient.class),
      keycloak, keycloakUsers, repository, mock(RoleRepository.class), mock(UserRoleRepository.class),
      mock(ACLService.class));
  private final UserEntity customer = new UserEntity();

  @BeforeEach void setup() {
    var tenant = new ObjectId();
    customer.setId(new ObjectId());
    customer.setEmail("a@example.org");
    customer.setUsername("a@example.org");
    customer.setPartyRelationships(List.of(PartyToPartyRelationship.builder().toPartyId(tenant)
        .relationshipTypeCode("TENANT").build()));
    when(repository.findById(customer.getId())).thenReturn(Optional.of(customer));
    when(tenants.getById(tenant.toHexString())).thenReturn(TenantResponse.builder().realm("portal").build());
    when(keycloak.realm("portal")).thenReturn(realm);
    when(realm.users()).thenReturn(accounts);
  }

  private UserRepresentation account(boolean verified, String userId) {
    var account = new UserRepresentation();
    account.setId("existing");
    account.setEmailVerified(verified);
    if (userId != null) account.setAttributes(Map.of("userId", List.of(userId)));
    when(accounts.searchByEmail("a@example.org", true)).thenReturn(List.of(account));
    return account;
  }

  private void provision() {
    service.provisionCustomerLogin(customer.getIdAsString());
  }

  @Test void createsTheAccountAndSendsTheInvitation() {
    when(accounts.searchByEmail("a@example.org", true)).thenReturn(List.of());
    when(keycloakUsers.createUser(eq(realm), any())).thenReturn("new");
    provision();
    assertEquals("new", customer.getExternalLoginId());
    verify(repository).save(customer);
    verify(keycloakUsers).sendVerifyEmail(realm, "new");
  }

  @Test void linksAVerifiedAccountOrOneMadeForThisCustomer() {
    account(true, null);
    provision();
    assertEquals("existing", customer.getExternalLoginId());
    customer.setExternalLoginId(null);
    account(false, customer.getIdAsString());
    provision();
    assertEquals("existing", customer.getExternalLoginId());
    verify(keycloakUsers, never()).createUser(any(), any());
  }

  @Test void refusesAnUnverifiedAccountItDidNotCreate() {
    account(false, "someone-else");
    var failure = assertThrows(ResponseStatusException.class, this::provision);
    assertEquals(409, failure.getStatusCode().value());
    assertNull(customer.getExternalLoginId());
    verify(repository, never()).save(any());
  }
}
