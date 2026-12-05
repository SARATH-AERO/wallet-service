package com.fintech.walletservice.wallet.api;

import com.fintech.walletservice.common.config.OpenApiConfig;
import com.fintech.walletservice.common.exception.ApiErrorResponse;
import com.fintech.walletservice.wallet.api.dto.CreateWalletRequest;
import com.fintech.walletservice.wallet.api.dto.WalletResponse;
import com.fintech.walletservice.wallet.internal.WalletService;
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
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/wallets")
@Tag(name = "2. Wallets", description = "Multi-currency user wallet management and Redis-cached balance queries")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
public class WalletController {

	private final WalletService walletService;

	public WalletController(WalletService walletService) {
		this.walletService = walletService;
	}

	@GetMapping("/me")
	@Operation(
			summary = "List my wallets",
			description = "Returns all currency wallets belonging to the authenticated user (cached in Redis for 60s)."
	)
	@ApiResponse(responseCode = "200", description = "List of user wallets")
	public ResponseEntity<List<WalletResponse>> getMyWallets(@AuthenticationPrincipal Jwt jwt) {
		Long userId = Long.valueOf(jwt.getSubject());
		return ResponseEntity.ok(walletService.getUserWallets(userId));
	}

	@GetMapping("/me/{currency}")
	@Operation(
			summary = "Get my wallet by currency",
			description = "Fetches balance, blockedAmount, and availableBalance for a specific 3-letter ISO currency."
	)
	@ApiResponse(responseCode = "200", description = "Wallet details")
	@ApiResponse(responseCode = "404", description = "Wallet not found for the specified currency",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	public ResponseEntity<WalletResponse> getMyWalletByCurrency(
			@AuthenticationPrincipal Jwt jwt,
			@Parameter(description = "3-letter ISO currency code", example = "INR")
			@PathVariable String currency
	) {
		Long userId = Long.valueOf(jwt.getSubject());
		return ResponseEntity.ok(walletService.getUserWalletByCurrency(userId, currency));
	}

	@PostMapping
	@Operation(
			summary = "Create a new currency wallet",
			description = "Creates a new ACTIVE wallet with zero balance for the requested currency if one does not already exist."
	)
	@ApiResponse(responseCode = "201", description = "Wallet created")
	@ApiResponse(responseCode = "409", description = "Wallet already exists for this currency",
			content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
	public ResponseEntity<WalletResponse> createWallet(
			@AuthenticationPrincipal Jwt jwt,
			@Valid @RequestBody CreateWalletRequest request
	) {
		Long userId = Long.valueOf(jwt.getSubject());
		WalletResponse created = walletService.createWalletForUser(userId, request.currency());
		return ResponseEntity.status(HttpStatus.CREATED).body(created);
	}
}