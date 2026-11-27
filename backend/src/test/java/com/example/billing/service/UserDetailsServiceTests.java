package com.example.billing.service;

import java.util.Optional;

import com.example.billing.model.User;
import com.example.billing.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class UserDetailsServiceTests {
	@Test
	void loadsEachStoredRoleAndIgnoresEmptyEntries() {
		var users = mock(UserRepository.class);
		var account = new User(1L, "alice@example.test", "hash", "CUST-001",
				"Alice", true, 1, "USER, , ADMIN");
		when(users.findByEmail(account.email())).thenReturn(Optional.of(account));

		var login = new UserDetailsServiceImpl(users).loadUserByUsername(account.email());

		assertThat(login.getAuthorities()).extracting(GrantedAuthority::getAuthority)
				.containsExactlyInAnyOrder("ROLE_USER", "ROLE_ADMIN");
	}
}
