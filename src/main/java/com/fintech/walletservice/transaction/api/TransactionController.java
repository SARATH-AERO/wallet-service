package com.fintech.walletservice.transaction.api;

import com.fintech.walletservice.transaction.api.dto.AddMoneyRequest;
import com.fintech.walletservice.transaction.api.dto.TransactionResponse;
import com.fintech.walletservice.transaction.internal.AddMoneyService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/transactions")
public class TransactionController {

	private final AddMoneyService addMoneyService;

	public TransactionController(AddMoneyService addMoneyService) {
		this.addMoneyService = addMoneyService;
	}

	@PostMapping("/add-money")
	public ResponseEntity<TransactionResponse> initiateAddMoney(
			@AuthenticationPrincipal Jwt jwt,
			@Valid @RequestBody AddMoneyRequest request
	) {
		Long userId = Long.valueOf(jwt.getSubject());
		TransactionResponse response = addMoneyService.initiateAddMoney(userId, request);
		return ResponseEntity.status(HttpStatus.ACCEPTED).body(response);
	}

	@GetMapping("/{referenceId}")
	public ResponseEntity<TransactionResponse> getTransactionStatus(
			@AuthenticationPrincipal Jwt jwt,
			@PathVariable String referenceId
	) {
		Long userId = Long.valueOf(jwt.getSubject());
		return ResponseEntity.ok(addMoneyService.getTransactionStatus(userId, referenceId));
	}
}