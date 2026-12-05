package com.fintech.walletservice.transaction.api;

import com.fintech.walletservice.common.config.OpenApiConfig;
import com.fintech.walletservice.common.exception.ApiErrorResponse;
import com.fintech.walletservice.idempotency.IdempotencyFacade.IdempotencyResult;
import com.fintech.walletservice.transaction.api.dto.MerchantPaymentRequest;
import com.fintech.walletservice.transaction.api.dto.RefundRequest;
import com.fintech.walletservice.transaction.api.dto.TransactionResponse;
import com.fintech.walletservice.transaction.internal.MerchantPaymentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.Objects;

@RestController
@RequestMapping("/api/v1/payments")
@Tag(name = "5. Merchant Payments & Refunds", description = "Customer-to-merchant checkout and partial/full merchant refunds")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
public class MerchantPaymentController {

	private final MerchantPaymentService merchantPaymentService;

	public MerchantPaymentController(MerchantPaymentService merchantPaymentService) {
		this.merchantPaymentService = merchantPaymentService;
	}

	@PostMapping("/merchant")
	@Operation(
			summary = "Pay a merchant",
			description = "Transfers funds from the authenticated customer's wallet to an ACTIVE merchant's wallet."
	)
	@ApiResponse(responseCode = "201", description = "Merchant payment settled")
	@ApiResponse(responseCode = "404", description = "Customer wallet or merchantCode not found",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	@ApiResponse(responseCode = "409", description = "Concurrent request in progress or DB lock timeout",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	@ApiResponse(responseCode = "422", description = "Insufficient available balance or Idempotency-Key payload mismatch",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	public ResponseEntity<TransactionResponse> payMerchant(
			@AuthenticationPrincipal Jwt jwt,
			@Parameter(description = "Unique client idempotency key (1–64 chars)", required = true, example = "pay-merch-998877")
			@RequestHeader("Idempotency-Key") String idempotencyKey,
			@Valid @RequestBody MerchantPaymentRequest request
	) {
		Long userId = Long.valueOf(Objects.requireNonNull(jwt.getSubject()));
		IdempotencyResult<TransactionResponse> result =
				merchantPaymentService.payMerchant(userId, idempotencyKey, request);
		return ResponseEntity.status(result.httpStatus()).body(result.body());
	}

	@PostMapping("/{referenceId}/refunds")
	@PreAuthorize("hasAnyRole('MERCHANT', 'ADMIN')")
	@Operation(
			summary = "Refund a merchant payment (partial or full)",
			description = "Restricted to the receiving merchant (ROLE_MERCHANT) or an administrator (ROLE_ADMIN). Supports multiple partial refunds up to the original payment amount."
	)
	@ApiResponse(responseCode = "201", description = "Refund transaction settled")
	@ApiResponse(responseCode = "404", description = "Original transaction not found",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	@ApiResponse(responseCode = "409", description = "Concurrent request in progress or DB lock timeout",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	@ApiResponse(responseCode = "422", description = "Refund exceeds remaining refundable amount, merchant has insufficient balance, or invalid transaction state",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	public ResponseEntity<TransactionResponse> refundPayment(
			@AuthenticationPrincipal Jwt jwt,
			Authentication authentication,
			@Parameter(description = "Reference ID of the original MERCHANT_PAYMENT", example = "TXN_A1B2C3D4E5F60718")
			@PathVariable String referenceId,
			@Parameter(description = "Unique client idempotency key (1–64 chars)", required = true, example = "refund-443322")
			@RequestHeader("Idempotency-Key") String idempotencyKey,
			@Valid @RequestBody RefundRequest request
	) {
		Long callerUserId = Long.valueOf(Objects.requireNonNull(jwt.getSubject()));
		boolean isAdmin = authentication.getAuthorities().stream()
				.anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));

		IdempotencyResult<TransactionResponse> result =
				merchantPaymentService.refundMerchantPayment(callerUserId, isAdmin, referenceId, idempotencyKey, request);
		return ResponseEntity.status(result.httpStatus()).body(result.body());
	}
}