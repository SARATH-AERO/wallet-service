package com.fintech.walletservice.user.api;

import com.fintech.walletservice.user.api.dto.AuthResponse;
import com.fintech.walletservice.user.api.dto.LoginRequest;
import com.fintech.walletservice.user.api.dto.RegisterRequest;
import com.fintech.walletservice.user.internal.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "1. Authentication", description = "User registration and JWT issuance")
public class AuthController {

	private final AuthService authService;

	public AuthController(AuthService authService) {
		this.authService = authService;
	}

	@PostMapping("/register")
	@Operation(
			summary = "Register a new user",
			description = "Creates an ACTIVE user with ROLE_USER, provisions a default INR wallet, and returns a Bearer JWT."
	)
	@ApiResponse(responseCode = "201", description = "User registered and default INR wallet created")
	public ResponseEntity<AuthResponse> register(@Valid @RequestBody RegisterRequest request) {
		return ResponseEntity.status(HttpStatus.CREATED).body(authService.register(request));
	}

	@PostMapping("/login")
	@Operation(
			summary = "Authenticate user",
			description = "Validates email and password and returns a signed HS256 Bearer JWT."
	)
	@ApiResponse(responseCode = "200", description = "Authentication successful")
	public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request) {
		return ResponseEntity.ok(authService.login(request));
	}
}