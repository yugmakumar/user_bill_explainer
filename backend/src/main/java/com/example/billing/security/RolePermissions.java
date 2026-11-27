package com.example.billing.security;

import java.util.Map;
import java.util.Collection;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.security.core.GrantedAuthority;

public final class RolePermissions {
	public static final String BILL_GRANT = "BILL_GRANT";

	private static final Map<String, Set<String>> GRANTS = Map.of(
			"ADMIN", Set.of(BILL_GRANT));

	private RolePermissions() {}

	public static String[] authoritiesFor(String storedRoles) {
		var authorities = new TreeSet<String>();
		for (String value : storedRoles.split(",")) {
			String role = value.trim();
			if (!role.isEmpty()) {
				authorities.add("ROLE_" + role);
				authorities.addAll(GRANTS.getOrDefault(role, Set.of()));
			}
		}
		return authorities.toArray(String[]::new);
	}

	public static Set<String> permissionsOf(Collection<? extends GrantedAuthority> authorities) {
		var permissions = new TreeSet<String>();
		for (var authority : authorities) {
			if (GRANTS.values().stream().anyMatch(grants -> grants.contains(authority.getAuthority()))) {
				permissions.add(authority.getAuthority());
			}
		}
		return permissions;
	}
}
