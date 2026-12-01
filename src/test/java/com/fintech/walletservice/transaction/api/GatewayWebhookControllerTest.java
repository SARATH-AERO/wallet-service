package com.fintech.walletservice.transaction.api;

import com.fintech.walletservice.common.security.JwtProperties;
import com.fintech.walletservice.common.security.SecurityConfig;
import com.fintech.walletservice.transaction.internal.GatewayWebhookService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(GatewayWebhookController.class)
@Import(SecurityConfig.class)
@EnableConfigurationProperties(JwtProperties.class)
@TestPropertySource(properties = {
		"app.jwt.secret=9f8e7d6c5b4a3f2e1d0c9b8a7f6e5d4c3b2a1f0e9d8c7b6a5f4e3d2c1b0a9f8e",
		"app.jwt.issuer=wallet-service",
		"app.jwt.expiration-seconds=3600",
		"app.webhook.secret=test-webhook-secret"
})
class GatewayWebhookControllerTest {

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private GatewayWebhookService gatewayWebhookService;

	@Test
	void handleWebhook_InvalidSecret_Returns401() throws Exception {
		mockMvc.perform(post("/api/v1/webhooks/payment-gateway")
						.header("X-Webhook-Secret", "wrong-secret")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"externalGatewayRef":"GW_123","status":"SUCCESS"}
								"""))
				.andExpect(status().isUnauthorized());

		verifyNoInteractions(gatewayWebhookService);
	}

	@Test
	void handleWebhook_ValidSecret_Returns200() throws Exception {
		mockMvc.perform(post("/api/v1/webhooks/payment-gateway")
						.header("X-Webhook-Secret", "test-webhook-secret")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"externalGatewayRef":"GW_123","status":"SUCCESS"}
								"""))
				.andExpect(status().isOk());

		verify(gatewayWebhookService).handleWebhook(any());
	}
}