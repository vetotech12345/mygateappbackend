package com.mygateapp.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.mygateapp.auth.dto.AuthDtos;
import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.society.repository.SocietyMembershipRepository;
import com.mygateapp.users.entity.User;
import com.mygateapp.users.enums.UserStatus;
import com.mygateapp.users.repository.UserRepository;
import com.mygateapp.users.service.UserMeService;
import com.mygateapp.users.service.UserService;
import java.time.Clock;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** Who may get an OTP with self sign-up ("Add Home") on and off ({@code app.auth.self-signup-enabled}). */
class AuthServiceSelfSignupTest {

    private static final String MOBILE = "9876543210";
    private static final AuthDtos.RequestOtpRequest REQUEST = new AuthDtos.RequestOtpRequest(MOBILE, "+91");

    private UserRepository users;
    private SocietyMembershipRepository memberships;
    private JdbcTemplate jdbc;
    private OtpService otp;

    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        memberships = mock(SocietyMembershipRepository.class);
        jdbc = mock(JdbcTemplate.class);
        otp = mock(OtpService.class);
        when(otp.issue(anyString(), anyString())).thenReturn(new OtpService.Challenge("req-1", 30, 300));
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), any(Object[].class))).thenReturn(false);
    }

    private AuthService service(boolean selfSignup) {
        return new AuthService(users, memberships, jdbc, otp, mock(RefreshTokenService.class), mock(UserMeService.class),
                mock(UserService.class), mock(com.mygateapp.audit.service.AuthAuditService.class), Clock.systemUTC(), selfSignup);
    }

    private User user(UserStatus status) {
        User user = new User();
        user.setCountryCode("+91");
        user.setMobile(MOBILE);
        user.setName("Asha Rao");
        user.setStatus(status);
        return user;
    }

    private static ErrorCode codeOf(Runnable call) {
        try {
            call.run();
        } catch (ApiException e) {
            return e.code();
        }
        throw new AssertionError("Expected an ApiException");
    }

    @Test
    void newNumberGetsAnOtpWhenSelfSignupIsOn() {
        when(users.findByCountryCodeAndMobile("+91", MOBILE)).thenReturn(Optional.empty());
        assertThat(service(true).requestOtp(REQUEST, "10.0.0.1").requestId()).isEqualTo("req-1");
    }

    @Test
    void userWithoutSocietyGetsAnOtpWhenSelfSignupIsOn() {
        when(users.findByCountryCodeAndMobile("+91", MOBILE)).thenReturn(Optional.of(user(UserStatus.ACTIVE)));
        when(memberships.existsByUserIdAndStatusIn(any(), any())).thenReturn(false);
        assertThat(service(true).requestOtp(REQUEST, "10.0.0.1").requestId()).isEqualTo("req-1");
    }

    @Test
    void newNumberIsNotRegisteredWhenSelfSignupIsOff() {
        when(users.findByCountryCodeAndMobile("+91", MOBILE)).thenReturn(Optional.empty());
        assertThat(codeOf(() -> service(false).requestOtp(REQUEST, "10.0.0.1"))).isEqualTo(ErrorCode.USER_NOT_REGISTERED);
        verify(otp, never()).issue(anyString(), anyString());
    }

    @Test
    void userWithoutSocietyIsRejectedWhenSelfSignupIsOff() {
        when(users.findByCountryCodeAndMobile("+91", MOBILE)).thenReturn(Optional.of(user(UserStatus.ACTIVE)));
        when(memberships.existsByUserIdAndStatusIn(any(), any())).thenReturn(false);
        assertThat(codeOf(() -> service(false).requestOtp(REQUEST, "10.0.0.1"))).isEqualTo(ErrorCode.NO_ACTIVE_MEMBERSHIP);
    }

    @Test
    void blockedAccountNeverGetsAnOtp() {
        when(users.findByCountryCodeAndMobile("+91", MOBILE)).thenReturn(Optional.of(user(UserStatus.INACTIVE)));
        assertThatThrownBy(() -> service(true).requestOtp(REQUEST, "10.0.0.1"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.USER_INACTIVE));
        assertThat(codeOf(() -> service(false).requestOtp(REQUEST, "10.0.0.1"))).isEqualTo(ErrorCode.USER_INACTIVE);
        verify(otp, never()).issue(anyString(), anyString());
    }
}
