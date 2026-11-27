package com.fintech.wallet_service.user.api.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
		@NotBlank @Size(max = 100) String name,
		@NotBlank @Email @Size(max = 255) String email,
		@NotBlank @Pattern(regexp = "^\\+?[0-9]{10,15}$", message = "Invalid mobile number") String mobileNumber,
		@NotBlank @Size(min = 8, max = 72) String password
) {}

