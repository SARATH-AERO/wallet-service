package com.fintech.walletservice.transaction.api;

import com.fintech.walletservice.common.config.OpenApiConfig;
import com.fintech.walletservice.common.exception.ApiErrorResponse;
import com.fintech.walletservice.idempotency.IdempotencyFacade.IdempotencyResult;
import com.fintech.walletservice.transaction.api.dto.TransactionResponse;
import com.fintech.walletservice.transaction.api.dto.TransferRequest;
import com.fintech.walletservice.transaction.internal.TransferService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.Objects;

@RestController
@RequestMapping("/api/v1/transfers")
@Tag(name = "4. P2P Transfers", description = "Instant peer-to-peer wallet transfers with double-entry accounting")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
public class TransferController {

	private final TransferService transferService;

	public TransferController(TransferService transferService) {
		this.transferService = transferService;
	}

	@PostMapping
	@Operation(
			summary = "Execute P2P transfer",
			description = "Atomically debits the sender's wallet, credits the recipient's wallet (looked up by email), and records balanced double-entry ledger rows."
	)
	@ApiResponse(responseCode = "201", description = "Transfer completed successfully")
	@ApiResponse(responseCode = "404", description = "Sender wallet, recipient email, or recipient wallet not found",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	@ApiResponse(responseCode = "409", description = "Concurrent request in progress or DB lock timeout",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	@ApiResponse(responseCode = "422", description = "Insufficient available balance or Idempotency-Key payload mismatch",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	public ResponseEntity<TransactionResponse> transfer(
			@AuthenticationPrincipal Jwt jwt,
			@Parameter(description = "Unique client idempotency key (1–64 chars)", required = true, example = "p2p-55667788")
			@RequestHeader("Idempotency-Key") String idempotencyKey,
			@Valid @RequestBody TransferRequest request
	) {
		Long userId = Long.valueOf(Objects.requireNonNull(jwt.getSubject()));
		IdempotencyResult<TransactionResponse> result = transferService.transfer(userId, idempotencyKey, request);
		return ResponseEntity.status(result.httpStatus()).body(result.body());
	}
}