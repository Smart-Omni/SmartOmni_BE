package com.smartomni.auth.service;

import com.smartomni.auth.dto.UserProfileResponse;
import com.smartomni.common.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class EmailVerificationServiceTest {

    private static final String P = "auth:email_otp:5:";

    @Mock private UserService userService;
    @Mock private EmailService emailService;
    @Mock private StringRedisTemplate redis;
    @Mock private ValueOperations<String, String> values;

    private EmailVerificationService service;

    @BeforeEach
    void setUp() {
        service = new EmailVerificationService(userService, emailService, redis);
        when(redis.opsForValue()).thenReturn(values);
        when(userService.getCurrentUserProfile(5L))
                .thenReturn(UserProfileResponse.builder().id(5L).email("c@x.test").build());
        when(values.setIfAbsent(eq(P + "cooldown"), anyString(), any())).thenReturn(true);
        when(values.increment(anyString())).thenReturn(1L);
    }

    @Test
    void sendsSixDigitsAndStoresOnlyTheHash() {
        service.sendCode(5L);
        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendEmailVerificationCode(eq("c@x.test"), code.capture());
        assertTrue(code.getValue().matches("\\d{6}"));
        verify(values).set(P + "code", EmailVerificationService.hash(5L, code.getValue()), EmailVerificationService.CODE_TTL);
    }

    @Test
    void refusesWhenVerifiedCoolingDownOrOverTheHourlyLimit() {
        when(values.increment(P + "sends")).thenReturn(6L);
        assertCode("OTP_SEND_LIMIT", () -> service.sendCode(5L));
        when(values.setIfAbsent(eq(P + "cooldown"), anyString(), any())).thenReturn(false);
        assertCode("OTP_RESEND_COOLDOWN", () -> service.sendCode(5L));
        when(userService.getCurrentUserProfile(5L))
                .thenReturn(UserProfileResponse.builder().id(5L).emailVerified(true).build());
        assertCode("EMAIL_ALREADY_VERIFIED", () -> service.sendCode(5L));
        verify(emailService, never()).sendEmailVerificationCode(any(), any());
    }

    @Test
    void mailFailureIsReported() {
        doThrow(new IllegalStateException("smtp")).when(emailService).sendEmailVerificationCode(any(), any());
        assertCode("EMAIL_SEND_FAILED", () -> service.sendCode(5L));
    }

    @Test
    void confirmsOnlyTheRightUnexpiredCodeWithinTheAttemptLimit() {
        assertCode("OTP_EXPIRED", () -> service.confirm(5L, "123456"));

        when(values.get(P + "code")).thenReturn(EmailVerificationService.hash(5L, "123456"));
        assertCode("OTP_INVALID", () -> service.confirm(5L, "000000"));

        when(values.increment(P + "attempts")).thenReturn(6L);
        assertCode("OTP_TOO_MANY_ATTEMPTS", () -> service.confirm(5L, "123456"));
        verify(redis).delete(P + "code");
        verify(userService, never()).markEmailVerified(any());

        when(values.increment(P + "attempts")).thenReturn(5L);
        service.confirm(5L, "123456");
        verify(userService).markEmailVerified(5L);
    }

    @ParameterizedTest
    @CsvSource({"0901 234 567,+84901234567", "84901234567,+84901234567", "+84901234567,+84901234567",
            "0065 8123 4567,+6581234567", "abc,abc"})
    void normalizesPhones(String raw, String expected) {
        assertEquals(expected, PhoneNumbers.normalize(raw));
    }

    private static void assertCode(String code, org.junit.jupiter.api.function.Executable call) {
        assertEquals(code, assertThrows(BusinessException.class, call).getErrorCode());
    }
}
