package com.example.billing.controller;

import java.util.List;
import java.util.Set;

import com.example.billing.dto.ActiveUser;
import com.example.billing.model.TelecomPlan;
import com.example.billing.security.RolePermissions;
import com.example.billing.service.BillingService;
import com.example.billing.service.UserDetailsServiceImpl;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class UserController {
	private final UserDetailsServiceImpl users;
	private final BillingService billing;

	public UserController(UserDetailsServiceImpl users, BillingService billing) {
		this.users = users;
		this.billing = billing;
	}

	public record CurrentUser(Set<String> permissions) {}

	@GetMapping("/api/me")
	public CurrentUser currentUser(Authentication authentication) {
		return new CurrentUser(RolePermissions.permissionsOf(authentication.getAuthorities()));
	}

	@GetMapping("/api/v1/me/plans")
	public List<TelecomPlan> currentPlans(Authentication authentication) {
		var user = users.getUserByEmail(authentication.getName());
		return billing.getActivePlansByUserId(user.userId());
	}

	@GetMapping("/api/v1/users/active")
	public List<ActiveUser> activeUsers(Authentication authentication) {
		return users.getActiveUsers(authentication.getName());
	}

	@GetMapping("/api/v1/users/{userId}/plans")
	public List<TelecomPlan> userPlans(@PathVariable String userId) {
		return billing.getActivePlansByUserId(userId);
	}
}
