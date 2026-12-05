package com.fintech.walletservice.common.observability;

import com.fintech.walletservice.AbstractIntegrationTest;
import com.fintech.walletservice.common.security.JwtTokenService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;

import static org.hamcrest.Matchers.emptyOrNullString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
		"spring.docker.compose.enabled=false",
		"spring.docker.compose.skip.in-tests=true",
		"app.reconciliation.initial-delay-ms=3600000",
		"app.reconciliation.fixed-delay-ms=3600000",
		"app.idempotency.cleanup-initial-delay-ms=3600000"
})
@AutoConfigureMockMvc
class RequestCorrelationIntegrationTest extends AbstractIntegrationTest {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JwtTokenService jwtTokenService;

	@Test
	void customRequestId_EchoedInHeaderAndIncludedIn404ApiErrorResponse() throws Exception {
		String token = jwtTokenService.generateToken(42L, "user@example.com", List.of("ROLE_USER"));
		String customTraceId = "trace-wallet-404-check";

		mockMvc.perform(get("/api/v1/wallets/me/EUR")
						.header("Authorization", "Bearer " + token)
						.header("X-Request-Id", customTraceId))
				.andExpect(status().isNotFound())
				.andExpect(header().string("X-Request-Id", customTraceId))
				.andExpect(jsonPath("$.status").value(404))
				.andExpect(jsonPath("$.traceId").value(customTraceId));
	}

	@Test
	void missingRequestId_GeneratesUuidAndMatchesTraceIdIn400ApiErrorResponse() throws Exception {
		MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"email": "", "password": ""}
								"""))
				.andExpect(status().isBadRequest())
				.andExpect(header().string("X-Request-Id", not(emptyOrNullString())))
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.traceId", not(emptyOrNullString())))
				.andReturn();

		String generatedHeader = result.getResponse().getHeader("X-Request-Id");
		assertNotNull(generatedHeader);
		String body = result.getResponse().getContentAsString();
		assertTrue(body.contains("\"traceId\":\"" + generatedHeader + "\""));
	}
}