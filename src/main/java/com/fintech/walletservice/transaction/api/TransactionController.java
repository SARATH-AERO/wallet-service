package com.fintech.walletservice.transaction.api;

import com.fintech.walletservice.common.config.OpenApiConfig;
import com.fintech.walletservice.common.exception.ApiErrorResponse;
import com.fintech.walletservice.idempotency.IdempotencyFacade.IdempotencyResult;
import com.fintech.walletservice.transaction.api.dto.AddMoneyRequest;
import com.fintech.walletservice.transaction.api.dto.TransactionResponse;
import com.fintech.walletservice.transaction.api.dto.WithdrawalRequest;
import com.fintech.walletservice.transaction.internal.AddMoneyService;
import com.fintech.walletservice.transaction.internal.TransactionStatus;
import com.fintech.walletservice.transaction.internal.TransactionType;
import com.fintech.walletservice.transaction.internal.TransferService;
import com.fintech.walletservice.transaction.internal.WithdrawalService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.Objects;

@RestController
@RequestMapping("/api/v1/transactions")
@Tag(name = "3. Deposits, Withdrawals & History", description = "Add-money deposits, bank payouts, status checks, and paginated statements")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
public class TransactionController {

	private final AddMoneyService addMoneyService;
	private final TransferService transferService;
	private final WithdrawalService withdrawalService;

	public TransactionController(
			AddMoneyService addMoneyService,
			TransferService transferService,
			WithdrawalService withdrawalService
	) {
		this.addMoneyService = addMoneyService;
		this.transferService = transferService;
		this.withdrawalService = withdrawalService;
	}

	@PostMapping("/add-money")
	@Operation(
			summary = "Initiate wallet deposit (Add Money)",
			description = "Creates an ADD_MONEY transaction and initiates a payment gateway charge. Final settlement occurs asynchronously via gateway webhook."
	)
	@ApiResponse(responseCode = "202", description = "Deposit initiated (PENDING or INITIATED if gateway timed out)")
	@ApiResponse(responseCode = "404", description = "User or wallet not found",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	@ApiResponse(responseCode = "409", description = "Duplicate request in flight or DB lock contention",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	@ApiResponse(responseCode = "422", description = "Idempotency-Key reused with a different request payload",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	public ResponseEntity<TransactionResponse> initiateAddMoney(
			@AuthenticationPrincipal Jwt jwt,
			@Parameter(description = "Unique client idempotency key (1–64 chars)", required = true, example = "add-money-9a8b7c6d")
			@RequestHeader("Idempotency-Key") String idempotencyKey,
			@Valid @RequestBody AddMoneyRequest request
	) {
		Long userId = Long.valueOf(Objects.requireNonNull(jwt.getSubject()));
		IdempotencyResult<TransactionResponse> result =
				addMoneyService.initiateAddMoney(userId, idempotencyKey, request);
		return ResponseEntity.status(result.httpStatus()).body(result.body());
	}

	@GetMapping("/{referenceId}")
	@Operation(
			summary = "Get transaction status",
			description = "Retrieves details and current lifecycle status for a transaction owned by the caller."
	)
	@ApiResponse(responseCode = "200", description = "Transaction details")
	@ApiResponse(responseCode = "404", description = "Transaction not found for the given referenceId",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	public ResponseEntity<TransactionResponse> getTransactionStatus(
			@AuthenticationPrincipal Jwt jwt,
			@Parameter(description = "Internal transaction reference ID", example = "TXN_A1B2C3D4E5F60718")
			@PathVariable String referenceId
	) {
		Long userId = Long.valueOf(Objects.requireNonNull(jwt.getSubject()));
		return ResponseEntity.ok(addMoneyService.getTransactionStatus(userId, referenceId));
	}

	@GetMapping
	@Operation(
			summary = "Get paginated transaction statement",
			description = "Returns transactions across all wallets owned by the caller, ordered newest first (createdAt DESC, id DESC)."
	)
	@ApiResponse(responseCode = "200", description = "Paginated transaction list")
	public ResponseEntity<Page<TransactionResponse>> getTransactionHistory(
			@AuthenticationPrincipal Jwt jwt,
			@Parameter(description = "Filter by transaction type") @RequestParam(required = false) TransactionType type,
			@Parameter(description = "Filter by transaction status") @RequestParam(required = false) TransactionStatus status,
			@Parameter(description = "Start timestamp (ISO-8601 UTC)", example = "2026-01-01T00:00:00Z") @RequestParam(required = false) Instant from,
			@Parameter(description = "End timestamp (ISO-8601 UTC)", example = "2026-12-31T23:59:59Z") @RequestParam(required = false) Instant to,
			@ParameterObject @PageableDefault(size = 20) Pageable pageable
	) {
		Long userId = Long.valueOf(Objects.requireNonNull(jwt.getSubject()));
		return ResponseEntity.ok(transferService.getTransactionHistory(userId, type, status, from, to, pageable));
	}

	@PostMapping("/withdrawals")
	@Operation(
			summary = "Initiate bank withdrawal",
			description = "Reserves funds in blockedAmount immediately and initiates an external payout. Settles or releases funds upon gateway webhook."
	)
	@ApiResponse(responseCode = "202", description = "Withdrawal accepted (PENDING, INITIATED on timeout, or FAILED on immediate gateway rejection)")
	@ApiResponse(responseCode = "404", description = "User or wallet not found",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	@ApiResponse(responseCode = "409", description = "Duplicate request in flight or DB lock contention",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	@ApiResponse(responseCode = "422", description = "Insufficient available balance or Idempotency-Key payload mismatch",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	public ResponseEntity<TransactionResponse> initiateWithdrawal(
			@AuthenticationPrincipal Jwt jwt,
			@Parameter(description = "Unique client idempotency key (1–64 chars)", required = true, example = "wd-11223344")
			@RequestHeader("Idempotency-Key") String idempotencyKey,
			@Valid @RequestBody WithdrawalRequest request
	) {
		Long userId = Long.valueOf(Objects.requireNonNull(jwt.getSubject()));
		IdempotencyResult<TransactionResponse> result =
				withdrawalService.initiateWithdrawal(userId, idempotencyKey, request);
		return ResponseEntity.status(result.httpStatus()).body(result.body());
	}
}