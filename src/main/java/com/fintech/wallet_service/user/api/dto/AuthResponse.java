package com.fintech.wallet_service.user.api.dto;

public record AuthResponse(
		String accessToken,
		String tokenType,
		long expiresIn,
		Long userId,
		String email
) {
	public static AuthResponse bearer(String token, long expiresIn, Long userId, String email) {
		return new AuthResponse(token, "Bearer", expiresIn, userId, email);
	}
}

