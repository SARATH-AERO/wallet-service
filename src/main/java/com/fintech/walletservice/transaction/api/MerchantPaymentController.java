package com.fintech.walletservice.transaction.api;

import com.fintech.walletservice.idempotency.IdempotencyFacade.IdempotencyResult;
import com.fintech.walletservice.transaction.api.dto.MerchantPaymentRequest;
import com.fintech.walletservice.transaction.api.dto.RefundRequest;
import com.fintech.walletservice.transaction.api.dto.TransactionResponse;
import com.fintech.walletservice.transaction.internal.MerchantPaymentService;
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
public class MerchantPaymentController {

	private final MerchantPaymentService merchantPaymentService;

	public MerchantPaymentController(MerchantPaymentService merchantPaymentService) {
		this.merchantPaymentService = merchantPaymentService;
	}

	@PostMapping("/merchant")
	public ResponseEntity<TransactionResponse> payMerchant(
			@AuthenticationPrincipal Jwt jwt,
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
	public ResponseEntity<TransactionResponse> refundPayment(
			@AuthenticationPrincipal Jwt jwt,
			Authentication authentication,
			@PathVariable String referenceId,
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