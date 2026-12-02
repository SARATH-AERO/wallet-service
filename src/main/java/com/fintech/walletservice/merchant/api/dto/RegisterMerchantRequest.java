package com.fintech.walletservice.merchant.api.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record RegisterMerchantRequest(
		@NotBlank(message = "Merchant code is required")
		@Size(max = 50, message = "Merchant code must be at most 50 characters")
		@Pattern(regexp = "^[A-Za-z0-9_-]+$", message = "Merchant code must be alphanumeric (with _ or -)")
		String merchantCode,

		@NotBlank(message = "Business name is required")
		@Size(max = 150, message = "Business name must be at most 150 characters")
		String businessName,

		@NotBlank(message = "Email is required")
		@Email(message = "Invalid email format")
		@Size(max = 255)
		String email,

		@NotBlank(message = "Mobile number is required")
		@Pattern(regexp = "^\\+?[0-9]{10,15}$", message = "Invalid mobile number")
		String mobileNumber,

		@NotBlank(message = "Password is required")
		@Size(min = 8, max = 72, message = "Password must be between 8 and 72 characters")
		String password
) {}