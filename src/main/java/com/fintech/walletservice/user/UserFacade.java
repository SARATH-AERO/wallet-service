package com.fintech.walletservice.user;

public interface UserFacade {

	void ensureUserActive(Long userId);

	Long getActiveUserIdByEmail(String email);
}