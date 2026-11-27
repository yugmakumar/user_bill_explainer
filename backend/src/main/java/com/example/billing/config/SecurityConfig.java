package com.example.billing.config;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;

import static org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.pathPattern;

@Configuration
public class SecurityConfig {
	@Bean
	public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
		var api = pathPattern("/api/**");
		var webhook = pathPattern(HttpMethod.POST, "/api/v1/payments/webhook");

		return http
				.authorizeHttpRequests(auth -> auth
						.requestMatchers(pathPattern(HttpMethod.GET, "/api/csrf"), webhook).permitAll()
						.anyRequest().authenticated())
				.formLogin(form -> form.loginPage("/login")
						.loginProcessingUrl("/api/login")
						.defaultSuccessUrl("/", true)
						.failureUrl("/login?error").permitAll())
				.httpBasic(AbstractHttpConfigurer::disable)
				.exceptionHandling(errors -> errors
						.defaultAuthenticationEntryPointFor(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED), api)
						.accessDeniedHandler((request, response, denied) -> {
							// CSRF checks can reject a POST before the login entry point runs.
							if (api.matches(request) && SecurityContextHolder.getContext().getAuthentication() == null) {
								response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
							} else {
								response.sendError(HttpServletResponse.SC_FORBIDDEN);
							}
						}))
				.csrf(csrf -> csrf.spa().ignoringRequestMatchers(webhook))
				.build();
	}
}
