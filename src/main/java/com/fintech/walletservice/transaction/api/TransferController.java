package com.fintech.walletservice.transaction.api;

import java.util.Objects;

import com.fintech.walletservice.idempotency.IdempotencyFacade.IdempotencyResult;
import com.fintech.walletservice.transaction.api.dto.TransactionResponse;
import com.fintech.walletservice.transaction.api.dto.TransferRequest;
import com.fintech.walletservice.transaction.internal.TransferService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/transfers")
public class TransferController {

	private final TransferService transferService;

	public TransferController(TransferService transferService) {
		this.transferService = transferService;
	}

	@PostMapping
	public ResponseEntity<TransactionResponse> transfer(
			@AuthenticationPrincipal Jwt jwt,
			@RequestHeader("Idempotency-Key") String idempotencyKey,
			@Valid @RequestBody TransferRequest request
	) {
		Long userId = Long.valueOf( Objects.requireNonNull( jwt.getSubject( ) ) );
		IdempotencyResult<TransactionResponse> result = transferService.transfer(userId, idempotencyKey, request);
		return ResponseEntity.status(result.httpStatus()).body(result.body());
	}
}