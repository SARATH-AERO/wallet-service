package com.fintech.wallet_service.wallet.api;

import com.fintech.wallet_service.wallet.api.dto.CreateWalletRequest;
import com.fintech.wallet_service.wallet.api.dto.WalletResponse;
import com.fintech.wallet_service.wallet.internal.WalletService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/wallets")
public class WalletController {

	private final WalletService walletService;

	public WalletController(WalletService walletService) {
		this.walletService = walletService;
	}

	@GetMapping("/me")
	public ResponseEntity<List<WalletResponse>> getMyWallets(@AuthenticationPrincipal Jwt jwt) {
		Long userId = Long.valueOf(jwt.getSubject());
		return ResponseEntity.ok(walletService.getUserWallets(userId));
	}

	@GetMapping("/me/{currency}")
	public ResponseEntity<WalletResponse> getMyWalletByCurrency(
			@AuthenticationPrincipal Jwt jwt,
			@PathVariable String currency
	) {
		Long userId = Long.valueOf(jwt.getSubject());
		return ResponseEntity.ok(walletService.getUserWalletByCurrency(userId, currency));
	}

	@PostMapping
	public ResponseEntity<WalletResponse> createWallet(
			@AuthenticationPrincipal Jwt jwt,
			@Valid @RequestBody CreateWalletRequest request
	) {
		Long userId = Long.valueOf(jwt.getSubject());
		WalletResponse created = walletService.createWalletForUser(userId, request.currency());
		return ResponseEntity.status(HttpStatus.CREATED).body(created);
	}
}
