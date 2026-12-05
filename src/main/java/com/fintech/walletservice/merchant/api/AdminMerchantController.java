package com.fintech.walletservice.merchant.api;

import com.fintech.walletservice.common.config.OpenApiConfig;
import com.fintech.walletservice.common.exception.ApiErrorResponse;
import com.fintech.walletservice.merchant.api.dto.MerchantResponse;
import com.fintech.walletservice.merchant.api.dto.RegisterMerchantRequest;
import com.fintech.walletservice.merchant.api.dto.UpdateMerchantStatusRequest;
import com.fintech.walletservice.merchant.internal.MerchantService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/merchants")
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "7. Admin Operations", description = "Administrative merchant onboarding, lifecycle control, and P2P transfer reversals (ROLE_ADMIN)")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
public class AdminMerchantController {

	private final MerchantService merchantService;

	public AdminMerchantController(MerchantService merchantService) {
		this.merchantService = merchantService;
	}

	@PostMapping
	@Operation(
			summary = "Onboard a new merchant",
			description = "Creates a merchant user account (ROLE_MERCHANT), provisions a default INR wallet, and registers the merchant profile."
	)
	@ApiResponse(responseCode = "201", description = "Merchant registered")
	@ApiResponse(responseCode = "409", description = "Merchant code, email, or mobile number already registered",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	public ResponseEntity<MerchantResponse> registerMerchant(@Valid @RequestBody RegisterMerchantRequest request) {
		MerchantResponse response = merchantService.registerMerchant(request);
		return ResponseEntity.status(HttpStatus.CREATED).body(response);
	}

	@PatchMapping("/{merchantCode}/status")
	@Operation(
			summary = "Update merchant status",
			description = "Transitions a merchant between ACTIVE, SUSPENDED, and CLOSED (CLOSED is terminal and cannot be reactivated)."
	)
	@ApiResponse(responseCode = "200", description = "Merchant status updated")
	@ApiResponse(responseCode = "404", description = "Merchant not found",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	@ApiResponse(responseCode = "422", description = "Invalid state transition (e.g., reactivating or suspending a CLOSED merchant)",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	public ResponseEntity<MerchantResponse> updateMerchantStatus(
			@Parameter(description = "Unique merchant code", example = "SWIGGY_01")
			@PathVariable String merchantCode,
			@Valid @RequestBody UpdateMerchantStatusRequest request
	) {
		return ResponseEntity.ok(merchantService.updateMerchantStatus(merchantCode, request.status()));
	}
}