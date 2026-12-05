package com.fintech.walletservice.transaction.api;

import com.fintech.walletservice.common.config.OpenApiConfig;
import com.fintech.walletservice.common.exception.ApiErrorResponse;
import com.fintech.walletservice.transaction.api.dto.GatewayWebhookRequest;
import com.fintech.walletservice.transaction.internal.GatewayWebhookService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@RestController
@RequestMapping("/api/v1/webhooks")
@Tag(name = "6. Payment Gateway Webhooks", description = "Asynchronous settlement callbacks from external payment providers")
@SecurityRequirement(name = OpenApiConfig.WEBHOOK_SECRET_AUTH)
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
	@Operation(
			summary = "Handle payment gateway settlement webhook",
			description = "Idempotently settles or fails PENDING ADD_MONEY and WITHDRAWAL transactions. Authenticated via constant-time X-Webhook-Secret comparison."
	)
	@ApiResponse(responseCode = "200", description = "Webhook processed (or safely ignored if duplicate)")
	@ApiResponse(responseCode = "404", description = "No transaction found matching externalGatewayRef",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	@ApiResponse(responseCode = "503", description = "Service Unavailable — Transaction is still in INITIATED state; gateway should retry shortly",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	public ResponseEntity<Void> handlePaymentGatewayWebhook(
			@Parameter(description = "Shared webhook secret key", required = true, example = "local-dev-webhook-secret-change-in-prod")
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