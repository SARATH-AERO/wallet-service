package com.fintech.walletservice.transaction.api;

import com.fintech.walletservice.common.config.OpenApiConfig;
import com.fintech.walletservice.common.exception.ApiErrorResponse;
import com.fintech.walletservice.idempotency.IdempotencyFacade.IdempotencyResult;
import com.fintech.walletservice.transaction.api.dto.ReversalRequest;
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
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.Objects;

@RestController
@RequestMapping("/api/v1/admin/transfers")
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "7. Admin Operations", description = "Administrative merchant onboarding, lifecycle control, and P2P transfer reversals (ROLE_ADMIN)")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
public class AdminTransferController {

	private final MerchantPaymentService merchantPaymentService;

	public AdminTransferController(MerchantPaymentService merchantPaymentService) {
		this.merchantPaymentService = merchantPaymentService;
	}

	@PostMapping("/{referenceId}/reverse")
	@Operation(
			summary = "Reverse a completed P2P transfer",
			description = "Reclaims the full transfer amount from the recipient's wallet back to the sender, marks the original P2P_TRANSFER as REVERSED, and creates a linked REVERSAL transaction."
	)
	@ApiResponse(responseCode = "201", description = "P2P transfer reversed")
	@ApiResponse(responseCode = "404", description = "Original P2P transfer not found",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	@ApiResponse(responseCode = "409", description = "Concurrent request in progress or DB lock timeout",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	@ApiResponse(responseCode = "422", description = "Recipient has insufficient balance to reverse, transaction is not a SUCCESS P2P_TRANSFER, or Idempotency-Key payload mismatch",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	public ResponseEntity<TransactionResponse> reverseP2PTransfer(
			@AuthenticationPrincipal Jwt jwt,
			@Parameter(description = "Reference ID of the original P2P_TRANSFER", example = "TXN_A1B2C3D4E5F60718")
			@PathVariable String referenceId,
			@Parameter(description = "Unique client idempotency key (1–64 chars)", required = true, example = "rev-99001122")
			@RequestHeader("Idempotency-Key") String idempotencyKey,
			@Valid @RequestBody(required = false) ReversalRequest request
	) {
		Long adminUserId = Long.valueOf(Objects.requireNonNull(jwt.getSubject()));
		IdempotencyResult<TransactionResponse> result =
				merchantPaymentService.reverseP2PTransfer(adminUserId, referenceId, idempotencyKey, request);
		return ResponseEntity.status(result.httpStatus()).body(result.body());
	}
}