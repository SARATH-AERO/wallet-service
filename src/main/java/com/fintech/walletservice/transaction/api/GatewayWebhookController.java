package com.fintech.walletservice.transaction.api;

import com.fintech.walletservice.transaction.api.dto.GatewayWebhookRequest;
import com.fintech.walletservice.transaction.internal.GatewayWebhookService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@RestController
@RequestMapping("/api/v1/webhooks")
public class GatewayWebhookController {

	private final GatewayWebhookService gatewayWebhookService;
	private final byte[] expectedSecretBytes;

	public GatewayWebhookController(
			GatewayWebhookService gatewayWebhookService,
			@Value("${app.webhook.secret}") String webhookSecret
	) {
		this.gatewayWebhookService = gatewayWebhookService;
		this.expectedSecretBytes = webhookSecret.getBytes(StandardCharsets.UTF_8);
	}

	@PostMapping("/payment-gateway")
	public ResponseEntity<Void> handlePaymentGatewayWebhook(
			@RequestHeader(value = "X-Webhook-Secret", required = false) String providedSecret,
			@Valid @RequestBody GatewayWebhookRequest request
	) {
		if (providedSecret == null || !MessageDigest.isEqual(
				expectedSecretBytes,
				providedSecret.getBytes(StandardCharsets.UTF_8)
		)) {
			return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
		}

		gatewayWebhookService.handleWebhook(request);
		return ResponseEntity.ok().build();
	}
}