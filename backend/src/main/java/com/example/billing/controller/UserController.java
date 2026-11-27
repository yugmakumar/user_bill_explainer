package com.example.billing.controller;

import java.util.Set;

import com.example.billing.security.RolePermissions;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class UserController {
	public record CurrentUser(Set<String> permissions) {}

	@GetMapping("/api/me")
	public CurrentUser currentUser(Authentication authentication) {
		return new CurrentUser(RolePermissions.permissionsOf(authentication.getAuthorities()));
	}
}
