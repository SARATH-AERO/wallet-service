package com.fintech.walletservice.merchant.api;

import com.fintech.walletservice.merchant.api.dto.MerchantResponse;
import com.fintech.walletservice.merchant.api.dto.RegisterMerchantRequest;
import com.fintech.walletservice.merchant.api.dto.UpdateMerchantStatusRequest;
import com.fintech.walletservice.merchant.internal.MerchantService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/merchants")
@PreAuthorize("hasRole('ADMIN')")
public class AdminMerchantController {

	private final MerchantService merchantService;

	public AdminMerchantController(MerchantService merchantService) {
		this.merchantService = merchantService;
	}

	@PostMapping
	public ResponseEntity<MerchantResponse> registerMerchant(@Valid @RequestBody RegisterMerchantRequest request) {
		MerchantResponse response = merchantService.registerMerchant(request);
		return ResponseEntity.status(HttpStatus.CREATED).body(response);
	}

	@PatchMapping("/{merchantCode}/status")
	public ResponseEntity<MerchantResponse> updateMerchantStatus(
			@PathVariable String merchantCode,
			@Valid @RequestBody UpdateMerchantStatusRequest request
	) {
		return ResponseEntity.ok(merchantService.updateMerchantStatus(merchantCode, request.status()));
	}
}