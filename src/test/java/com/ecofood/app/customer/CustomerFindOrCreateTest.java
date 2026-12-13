package com.ecofood.app.customer;

import static com.ecofood.app.customer.CustomerFixtures.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.ecofood.app.auth.service.KeycloakTokenVerifier;
import com.ecofood.app.customer.security.CustomerIdentity;
import com.ecofood.app.userACL.entity.UserCategory;
import com.ecofood.app.userACL.entity.UserEntity;
import com.ecofood.core.client.CoreCustomerInvitationClient;
import com.ecofood.core.client.CoreTenantQueryClient;
import com.ecofood.core.client.CoreUserClient;
import com.ecofood.core.dto.CustomerIdentityDtos;
import java.util.List;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.web.server.ResponseStatusException;

class CustomerFindOrCreateTest {
  private final MongoOperations session = mock(MongoOperations.class);
  private final CoreUserClient users = mock(CoreUserClient.class);
  private final CoreCustomerInvitationClient invitations = mock(CoreCustomerInvitationClient.class);
  private final CustomerIdentity identity = new CustomerIdentity(mock(MongoTemplate.class),
      mock(CoreTenantQueryClient.class), mock(KeycloakTokenVerifier.class), settings(), users, invitations);

  private String sell(String email, String firstName) {
    return identity.findOrCreate(session, new CustomerIdentityDtos.Buyer("seller", email, firstName, null));
  }

  private void found(UserEntity... rows) {
    when(session.find(any(Query.class), eq(UserEntity.class))).thenReturn(List.of(rows));
  }

  private UserEntity account(String category, String login) {
    var user = new UserEntity();
    user.setId(new ObjectId());
    user.setExternalLoginId(login);
    user.setUserCategory(UserCategory.builder().userCategoryCode(category).build());
    return user;
  }

  @Test void newEmailCreatesACustomerWithAnEmailDerivedIdAndQueuesTheInvitationForTheSeller() {
    found();
    String id = sell(" New@Example.org ", " Jane ");
    assertEquals(CustomerIdentity.idForEmail("new@example.org").toHexString(), id);
    verify(users).createCustomer(eq(session), argThat(c -> id.equals(c.id()) && "new@example.org".equals(c.email())
        && "Jane".equals(c.firstName()) && TENANT.equals(c.tenantId())));
    verify(invitations).queue(session, "seller", id, "new@example.org");
  }

  @Test void activeCustomerIsReusedRenamedAndNotInvitedAgain() {
    var existing = account("CUSTOMER", "login");
    found(existing);
    assertEquals(existing.getIdAsString(), sell("a@b.com", "Jane"));
    verify(session).updateFirst(any(Query.class), any(), eq(UserEntity.class));
    verifyNoInteractions(users, invitations);
  }

  @Test void customerWithoutALoginIsInvited() {
    var existing = account("CUSTOMER", null);
    found(existing);
    sell("a@b.com", null);
    verify(invitations).queue(session, "seller", existing.getIdAsString(), "a@b.com");
    verifyNoInteractions(users);
  }

  @Test void emailOfANonCustomerOrOfTwoCustomersIsRejected() {
    found(account("PARTNER", "login"));
    assertEquals(409, assertThrows(ResponseStatusException.class, () -> sell("a@b.com", null)).getStatusCode().value());
    found(account("CUSTOMER", "a"), account("CUSTOMER", "b"));
    assertEquals(409, assertThrows(ResponseStatusException.class, () -> sell("a@b.com", null)).getStatusCode().value());
    verifyNoInteractions(users, invitations);
  }
}
