package com.example.billing.service;

import java.util.Optional;

import com.example.billing.model.User;
import com.example.billing.repository.UserRepository;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.security.core.GrantedAuthority;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class UserDetailsServiceTests {
	@ParameterizedTest
	@CsvSource(delimiter = '|', value = {
			"USER | ROLE_USER",
			"ADMIN | ROLE_ADMIN,BILL_GRANT",
			"USER, , ADMIN | ROLE_USER,ROLE_ADMIN,BILL_GRANT",
			"BILL_GRANT | ROLE_BILL_GRANT"
	})
	void resolvesRolesAndGrants(String roles, String expected) {
		var users = mock(UserRepository.class);
		var account = new User(1L, "alice@example.test", "hash", "CUST-001",
				"Alice", true, 1, roles);
		when(users.findByEmailForLogin(account.email())).thenReturn(Optional.of(account));

		var login = new UserDetailsServiceImpl(users).loadUserByUsername(account.email());

		assertThat(login.getAuthorities()).extracting(GrantedAuthority::getAuthority)
				.containsExactlyInAnyOrder(expected.split(","));
	}
}
