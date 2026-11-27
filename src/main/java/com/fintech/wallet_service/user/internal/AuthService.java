package com.fintech.wallet_service.user.internal;

import com.fintech.wallet_service.common.exception.AccountBlockedException;
import com.fintech.wallet_service.common.exception.DuplicateResourceException;
import com.fintech.wallet_service.common.security.JwtTokenService;
import com.fintech.wallet_service.user.api.dto.AuthResponse;
import com.fintech.wallet_service.user.api.dto.LoginRequest;
import com.fintech.wallet_service.user.api.dto.RegisterRequest;
import com.fintech.wallet_service.wallet.WalletFacade;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class AuthService {

	private static final String DEFAULT_USER_ROLE = "ROLE_USER";

	private final UserRepository userRepository;
	private final RoleRepository roleRepository;
	private final PasswordEncoder passwordEncoder;
	private final JwtTokenService jwtTokenService;
	private final WalletFacade walletFacade;

	public AuthService(
			UserRepository userRepository,
			RoleRepository roleRepository,
			PasswordEncoder passwordEncoder,
			JwtTokenService jwtTokenService,
			WalletFacade walletFacade
	) {
		this.userRepository = userRepository;
		this.roleRepository = roleRepository;
		this.passwordEncoder = passwordEncoder;
		this.jwtTokenService = jwtTokenService;
		this.walletFacade = walletFacade;
	}

	@Transactional
	public AuthResponse register(RegisterRequest request) {
		String normalizedEmail = request.email().toLowerCase().trim();
		String normalizedMobile = request.mobileNumber().trim();

		if (userRepository.existsByEmail(normalizedEmail)) {
			throw new DuplicateResourceException("Email already registered");
		}
		if (userRepository.existsByMobileNumber(normalizedMobile)) {
			throw new DuplicateResourceException("Mobile number already registered");
		}

		Role defaultRole = roleRepository.findByName(DEFAULT_USER_ROLE)
				.orElseThrow(() -> new IllegalStateException("Default role not configured: " + DEFAULT_USER_ROLE));

		User user = User.builder()
				.name(request.name().trim())
				.email(normalizedEmail)
				.mobileNumber(normalizedMobile)
				.passwordHash(passwordEncoder.encode(request.password()))
				.status(UserStatus.ACTIVE)
				.build();
		user.addRole(defaultRole);

		User savedUser;

		try {
			savedUser = userRepository.saveAndFlush(user);
		} catch ( DataIntegrityViolationException ex) {
			String rootMessage = ex.getMostSpecificCause().getMessage();
			if (rootMessage != null && rootMessage.contains("uk_users_mobile")) {
				throw new DuplicateResourceException("Mobile number already registered");
			}
			throw new DuplicateResourceException("Email or mobile number already registered");
		}

		// Provision default INR wallet in the same transaction
		walletFacade.createDefaultWallet(savedUser.getId(), "INR");

		List<String> roleNames = extractRoleNames(savedUser);
		String token = jwtTokenService.generateToken(savedUser.getId(), savedUser.getEmail(), roleNames);

		return AuthResponse.bearer(
				token,
				jwtTokenService.getExpirationSeconds(),
				savedUser.getId(),
				savedUser.getEmail()
		);
	}

	@Transactional(readOnly = true)
	public AuthResponse login(LoginRequest request) {
		String normalizedEmail = request.email().toLowerCase().trim();

		User user = userRepository.findByEmail(normalizedEmail)
				.orElseThrow(() -> new BadCredentialsException("Invalid email or password"));

		if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
			throw new BadCredentialsException("Invalid email or password");
		}

		if (user.getStatus() != UserStatus.ACTIVE) {
			throw new AccountBlockedException("User account is " + user.getStatus());
		}

		List<String> roleNames = extractRoleNames(user);
		String token = jwtTokenService.generateToken(user.getId(), user.getEmail(), roleNames);

		return AuthResponse.bearer(
				token,
				jwtTokenService.getExpirationSeconds(),
				user.getId(),
				user.getEmail()
		);
	}

	private List<String> extractRoleNames(User user) {
		return user.getRoles().stream()
				.map(Role::getName)
				.sorted()
				.toList();
	}
}
