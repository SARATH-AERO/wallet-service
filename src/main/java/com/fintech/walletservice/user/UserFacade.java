package com.fintech.walletservice.user;

public interface UserFacade {

	void ensureUserActive(Long userId);

	Long getActiveUserIdByEmail(String email);

	String getUserEmailById(Long userId);

	Long createUserWithRole(String name, String email, String mobileNumber, String rawPassword, String roleName);
}