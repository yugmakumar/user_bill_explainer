package com.example.billing.filter;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class RequestIdFilterTests {
	@Test
	void logsSharedAttemptWithIndependentRequestIdsAndCleansUp() throws Exception {
		String attempt = UUID.randomUUID().toString();
		String first = runRequest(attempt, attempt);
		assertThat(runRequest(attempt, attempt)).isNotEqualTo(first);
		runRequest("invalid", null);
		runRequest(null, null);
	}

	private String runRequest(String supplied, String expected) throws Exception {
		var request = new MockHttpServletRequest("GET", "/api/v1/me/bills/latest");
		if (supplied != null) request.addHeader("X-Client-Trace-ID", supplied);
		var response = new MockHttpServletResponse();
		new RequestIdFilter().doFilter(request, response, (req, res) -> {
			assertThat(MDC.get("attemptId")).isEqualTo(expected);
			assertThat(MDC.get("requestId")).isEqualTo(response.getHeader("X-Request-ID"));
		});
		assertThat(MDC.get("attemptId")).isNull();
		return response.getHeader("X-Request-ID");
	}
}
