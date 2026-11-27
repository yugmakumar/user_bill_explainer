package com.example.billing.filter;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.concurrent.TimeUnit;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestIdFilter extends OncePerRequestFilter {
	private static final Pattern TRACE_ID = Pattern.compile("[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}");

	private static final Logger log = LoggerFactory.getLogger(RequestIdFilter.class);

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !request.getRequestURI().startsWith(request.getContextPath() + "/api/");
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String requestId = UUID.randomUUID().toString();
		response.setHeader("X-Request-ID", requestId);
		long start = System.nanoTime();
		String attemptId = request.getHeader("X-Client-Trace-ID");
		try (var context = MDC.putCloseable("requestId", requestId);
				var attempt = attemptId != null && TRACE_ID.matcher(attemptId).matches()
						? MDC.putCloseable("attemptId", attemptId) : null) {
			try {
				chain.doFilter(request, response);
			} catch (IOException | ServletException | RuntimeException ex) {
				log.error("{} {} failed", request.getMethod(), request.getRequestURI(), ex);
				throw ex;
			}
			log.info("{} {} status={} durationMs={}", request.getMethod(), request.getRequestURI(),
					response.getStatus(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
		}
	}
}
