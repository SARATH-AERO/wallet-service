package com.fintech.walletservice.user.internal;

import com.fintech.walletservice.common.exception.AccountBlockedException;
import com.fintech.walletservice.common.exception.DuplicateResourceException;
import com.fintech.walletservice.common.exception.ResourceNotFoundException;
import com.fintech.walletservice.user.UserFacade;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserService implements UserFacade {

	private final UserRepository userRepository;
	private final RoleRepository roleRepository;
	private final PasswordEncoder passwordEncoder;

	public UserService(
			UserRepository userRepository,
			RoleRepository roleRepository,
			PasswordEncoder passwordEncoder
	) {
		this.userRepository = userRepository;
		this.roleRepository = roleRepository;
		this.passwordEncoder = passwordEncoder;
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
		UserRepository.UserIdStatusView user = userRepository.findIdAndStatusByEmail(normalized)
				.orElseThrow(() -> new ResourceNotFoundException("Receiver not found for email: " + normalized));
		if (user.getStatus() != UserStatus.ACTIVE) {
			throw new AccountBlockedException("Receiver account is " + user.getStatus());
		}
		return user.getId();
	}

	@Override
	@Transactional
	public Long createUserWithRole(
			String name,
			String email,
			String mobileNumber,
			String rawPassword,
			String roleName
	) {
		String normalizedEmail = email.toLowerCase().trim();
		String normalizedMobile = mobileNumber.trim();

		if (userRepository.existsByEmail(normalizedEmail)) {
			throw new DuplicateResourceException("Email already registered");
		}
		if (userRepository.existsByMobileNumber(normalizedMobile)) {
			throw new DuplicateResourceException("Mobile number already registered");
		}

		Role role = roleRepository.findByName(roleName)
				.orElseThrow(() -> new IllegalStateException("Role not configured: " + roleName));

		User user = User.builder()
				.name(name.trim())
				.email(normalizedEmail)
				.mobileNumber(normalizedMobile)
				.passwordHash(passwordEncoder.encode(rawPassword))
				.status(UserStatus.ACTIVE)
				.build();
		user.addRole(role);

		try {
			return userRepository.saveAndFlush(user).getId();
		} catch (DataIntegrityViolationException ex) {
			String rootMessage = ex.getMostSpecificCause().getMessage();
			if (rootMessage != null && rootMessage.contains("uk_users_mobile")) {
				throw new DuplicateResourceException("Mobile number already registered");
			}
			throw new DuplicateResourceException("Email or mobile number already registered");
		}
	}

	@Override
	@Transactional(readOnly = true)
	public String getUserEmailById(Long userId) {
		return userRepository.findById(userId)
				.map(User::getEmail)
				.orElseThrow(() -> new ResourceNotFoundException("User not found: " + userId));
	}
}