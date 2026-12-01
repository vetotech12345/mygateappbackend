package com.mygateapp.auth.service;

import com.mygateapp.auth.dto.AuthDtos;
import com.mygateapp.common.MobileNumbers;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.society.entity.SocietyMembership;
import com.mygateapp.society.repository.SocietyMembershipRepository;
import com.mygateapp.users.entity.User;
import com.mygateapp.users.repository.UserRepository;
import com.mygateapp.users.service.UserMeService;
import com.mygateapp.users.service.UserService;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Mobile + OTP authentication.
 *
 * <p>With self sign-up on ({@code app.auth.self-signup-enabled}, the default), any number can sign in: verifying the
 * OTP of a new number creates its account, which has no society access until the society office approves an
 * "Add Home" request ({@code /api/v1/onboarding}). With it off, only existing users with an active or pending
 * society membership (or a platform role) can sign in, and OTP verification never creates accounts. Inactive
 * (blocked) accounts can never sign in.
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private final UserRepository users;
    private final SocietyMembershipRepository memberships;
    private final JdbcTemplate jdbc;
    private final OtpService otpService;
    private final RefreshTokenService refreshTokens;
    private final UserMeService userMeService;
    private final UserService userService;
    private final Clock clock;
    private final boolean selfSignup;

    public AuthService(UserRepository users, SocietyMembershipRepository memberships, JdbcTemplate jdbc,
                       OtpService otpService, RefreshTokenService refreshTokens, UserMeService userMeService,
                       UserService userService, Clock clock,
                       @Value("${app.auth.self-signup-enabled:true}") boolean selfSignup) {
        this.users = users;
        this.memberships = memberships;
        this.jdbc = jdbc;
        this.otpService = otpService;
        this.refreshTokens = refreshTokens;
        this.userMeService = userMeService;
        this.userService = userService;
        this.clock = clock;
        this.selfSignup = selfSignup;
    }

    @Transactional(readOnly = true)
    public AuthDtos.OtpChallengeResponse requestOtp(AuthDtos.RequestOtpRequest request, String clientIp) {
        String countryCode = MobileNumbers.normalizeCountryCode(request.countryCode());
        String mobile = MobileNumbers.normalize(countryCode, request.mobile(), "mobile");
        otpService.checkRequestLimits(countryCode, mobile, clientIp);
        Optional<User> user = loginAllowed(countryCode, mobile);
        OtpService.Challenge challenge = otpService.issue(countryCode, mobile);
        if (user.isPresent()) {
            log.info("OTP requested for user {}", user.get().getId());
        } else {
            log.info("OTP requested for a new number (self sign-up)");
        }
        return new AuthDtos.OtpChallengeResponse(challenge.requestId(), challenge.resendAfterSeconds(), challenge.expiresInSeconds());
    }

    @Transactional
    public AuthDtos.TokenResponse verifyOtp(AuthDtos.VerifyOtpRequest request, String clientIp, String userAgent) {
        String countryCode = MobileNumbers.normalizeCountryCode(request.countryCode());
        String mobile = MobileNumbers.normalize(countryCode, request.mobile(), "mobile");
        otpService.verify(countryCode, mobile, request.otp(), request.requestId(), clientIp);
        Optional<User> existing = loginAllowed(countryCode, mobile);
        User user = existing.orElseGet(() -> {
            User created = userService.findOrCreate(countryCode, mobile, null, null);
            log.info("New account {} created by OTP sign-in (self sign-up)", created.getId());
            return created;
        });
        user.setLastLoginAt(clock.instant());
        RefreshTokenService.IssuedTokens tokens = refreshTokens.createSession(user.getId(), clientIp, userAgent);
        log.info("User {} signed in (session {})", user.getId(), tokens.sessionId());
        return response(tokens);
    }

    @Transactional(noRollbackFor = ApiException.class)
    public AuthDtos.TokenResponse refresh(AuthDtos.RefreshRequest request, String clientIp, String userAgent) {
        return response(refreshTokens.rotate(request.refreshToken(), clientIp, userAgent));
    }

    @Transactional
    public void logout(AuthDtos.LogoutRequest request) {
        if (request != null && StringUtils.hasText(request.refreshToken())) {
            refreshTokens.revoke(request.refreshToken());
        }
    }

    private AuthDtos.TokenResponse response(RefreshTokenService.IssuedTokens tokens) {
        return new AuthDtos.TokenResponse(tokens.accessToken(), tokens.refreshToken(), "Bearer", tokens.expiresIn(),
                tokens.refreshExpiresIn(), userMeService.build(tokens.userId()));
    }

    /**
     * The account of this number if it may sign in, or empty for a new number when self sign-up is on. Throws when
     * the number may not sign in.
     */
    private Optional<User> loginAllowed(String countryCode, String mobile) {
        Optional<User> found = users.findByCountryCodeAndMobile(countryCode, mobile);
        if (found.isEmpty()) {
            if (selfSignup) {
                return Optional.empty();
            }
            throw new ApiException(ErrorCode.USER_NOT_REGISTERED);
        }
        User user = found.get();
        if (!user.isActive()) {
            throw new ApiException(ErrorCode.USER_INACTIVE);
        }
        if (selfSignup) {
            return found;
        }
        boolean platformRole = Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM user_roles WHERE user_id = ?)", Boolean.class, user.getId()));
        boolean member = memberships.existsByUserIdAndStatusIn(user.getId(),
                List.of(SocietyMembership.Status.ACTIVE, SocietyMembership.Status.PENDING));
        if (!platformRole && !member) {
            throw new ApiException(ErrorCode.NO_ACTIVE_MEMBERSHIP);
        }
        return found;
    }
}
