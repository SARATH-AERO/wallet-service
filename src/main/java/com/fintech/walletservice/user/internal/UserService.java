package com.fintech.walletservice.user.internal;

import com.fintech.walletservice.common.exception.AccountBlockedException;
import com.fintech.walletservice.common.exception.ResourceNotFoundException;
import com.fintech.walletservice.user.UserFacade;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserService implements UserFacade {

	private final UserRepository userRepository;

	public UserService(UserRepository userRepository) {
		this.userRepository = userRepository;
	}

	@Override
	@Transactional(readOnly = true)
	public void ensureUserActive(Long userId) {
		User user = userRepository.findById(userId)
				.orElseThrow(() -> new ResourceNotFoundException("User not found: " + userId));
		if (user.getStatus() != UserStatus.ACTIVE) {
			throw new AccountBlockedException("User account is " + user.getStatus());
		}
	}

	@Override
	@Transactional(readOnly = true)
	public Long getActiveUserIdByEmail(String email) {
		String normalized = email.toLowerCase().trim();
		User user = userRepository.findByEmail(normalized)
				.orElseThrow(() -> new ResourceNotFoundException("Receiver not found for email: " + normalized));
		if (user.getStatus() != UserStatus.ACTIVE) {
			throw new AccountBlockedException("Receiver account is " + user.getStatus());
		}
		return user.getId();
	}
}