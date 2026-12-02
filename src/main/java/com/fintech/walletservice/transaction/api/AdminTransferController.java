package com.fintech.walletservice.transaction.api;

import com.fintech.walletservice.idempotency.IdempotencyFacade.IdempotencyResult;
import com.fintech.walletservice.transaction.api.dto.ReversalRequest;
import com.fintech.walletservice.transaction.api.dto.TransactionResponse;
import com.fintech.walletservice.transaction.internal.MerchantPaymentService;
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
public class AdminTransferController {

	private final MerchantPaymentService merchantPaymentService;

	public AdminTransferController(MerchantPaymentService merchantPaymentService) {
		this.merchantPaymentService = merchantPaymentService;
	}

	@PostMapping("/{referenceId}/reverse")
	public ResponseEntity<TransactionResponse> reverseP2PTransfer(
			@AuthenticationPrincipal Jwt jwt,
			@PathVariable String referenceId,
			@RequestHeader("Idempotency-Key") String idempotencyKey,
			@Valid @RequestBody(required = false) ReversalRequest request
	) {
		Long adminUserId = Long.valueOf(Objects.requireNonNull(jwt.getSubject()));
		IdempotencyResult<TransactionResponse> result =
				merchantPaymentService.reverseP2PTransfer(adminUserId, referenceId, idempotencyKey, request);
		return ResponseEntity.status(result.httpStatus()).body(result.body());
	}
}