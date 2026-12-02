package com.fintech.walletservice.transaction.api;

import java.time.Instant;
import java.util.Objects;

import com.fintech.walletservice.idempotency.IdempotencyFacade;
import com.fintech.walletservice.transaction.api.dto.AddMoneyRequest;
import com.fintech.walletservice.transaction.api.dto.TransactionResponse;
import com.fintech.walletservice.transaction.api.dto.WithdrawalRequest;
import com.fintech.walletservice.transaction.internal.AddMoneyService;
import com.fintech.walletservice.transaction.internal.TransactionStatus;
import com.fintech.walletservice.transaction.internal.TransactionType;
import com.fintech.walletservice.transaction.internal.TransferService;
import com.fintech.walletservice.transaction.internal.WithdrawalService;
import jakarta.validation.Valid;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/transactions")
public class TransactionController {

	private final AddMoneyService addMoneyService;
	private final TransferService   transferService;
	private final WithdrawalService withdrawalService;
	private final IdempotencyFacade idempotencyFacade;

	public TransactionController(
			AddMoneyService addMoneyService,
			TransferService transferService,
			WithdrawalService withdrawalService,
			IdempotencyFacade idempotencyFacade
	) {
		this.addMoneyService = addMoneyService;
		this.transferService = transferService;
		this.withdrawalService = withdrawalService;
		this.idempotencyFacade = idempotencyFacade;
	}

	@PostMapping("/add-money")
	public ResponseEntity<TransactionResponse> initiateAddMoney(
			@AuthenticationPrincipal Jwt jwt,
			@RequestHeader("Idempotency-Key") String idempotencyKey,
			@Valid @RequestBody AddMoneyRequest request
	) {
		Long userId = Long.valueOf(Objects.requireNonNull(jwt.getSubject()));
		IdempotencyFacade.IdempotencyResult<TransactionResponse> result = idempotencyFacade.executeIdempotent(
				userId,
				idempotencyKey,
				request,
				HttpStatus.ACCEPTED.value(),
				TransactionResponse.class,
				() -> addMoneyService.initiateAddMoney(userId, idempotencyKey, request)
		);
		return ResponseEntity.status(result.httpStatus()).body(result.body());
	}

	@GetMapping("/{referenceId}")
	public ResponseEntity<TransactionResponse> getTransactionStatus(
			@AuthenticationPrincipal Jwt jwt,
			@PathVariable String referenceId
	) {
		Long userId = Long.valueOf( Objects.requireNonNull( jwt.getSubject( ) ) );
		return ResponseEntity.ok(addMoneyService.getTransactionStatus(userId, referenceId));
	}

	@GetMapping
	public ResponseEntity<Page<TransactionResponse>> getTransactionHistory(
			@AuthenticationPrincipal Jwt jwt,
			@RequestParam(required = false) TransactionType type,
			@RequestParam(required = false) TransactionStatus status,
			@RequestParam(required = false) Instant from,
			@RequestParam(required = false) Instant to,
			@PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable
	) {
		Long userId = Long.valueOf(Objects.requireNonNull(jwt.getSubject()));
		return ResponseEntity.ok(transferService.getTransactionHistory(userId, type, status, from, to, pageable));
	}

	@PostMapping("/withdrawals")
	public ResponseEntity<TransactionResponse> initiateWithdrawal(
			@AuthenticationPrincipal Jwt jwt,
			@RequestHeader("Idempotency-Key") String idempotencyKey,
			@Valid @RequestBody WithdrawalRequest request
	) {
		Long userId = Long.valueOf(Objects.requireNonNull(jwt.getSubject()));
		IdempotencyFacade.IdempotencyResult<TransactionResponse> result =
				withdrawalService.initiateWithdrawal(userId, idempotencyKey, request);
		return ResponseEntity.status(result.httpStatus()).body(result.body());
	}
}