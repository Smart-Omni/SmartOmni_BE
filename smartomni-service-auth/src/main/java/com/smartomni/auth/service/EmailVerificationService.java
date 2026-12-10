package com.smartomni.auth.service;

import com.smartomni.auth.dto.UserProfileResponse;
import com.smartomni.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;

/**
 * Proves that a customer owns their email with a 6-digit OTP. State lives in Redis only.
 * Not transactional: SMTP must not hold a database connection.
 */
@Service
@RequiredArgsConstructor
public class EmailVerificationService {

    static final Duration CODE_TTL = Duration.ofMinutes(10);
    static final Duration RESEND_COOLDOWN = Duration.ofSeconds(60);
    static final Duration SEND_WINDOW = Duration.ofHours(1);
    static final int MAX_SENDS_PER_WINDOW = 5;
    static final int MAX_ATTEMPTS = 5;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserService userService;
    private final EmailService emailService;
    private final StringRedisTemplate redis;

    public void sendCode(Long userId) {
        UserProfileResponse user = userService.getCurrentUserProfile(userId);
        if (user.isEmailVerified()) {
            throw new BusinessException("Email đã được xác minh", HttpStatus.CONFLICT, "EMAIL_ALREADY_VERIFIED");
        }
        if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key(userId, "cooldown"), "1", RESEND_COOLDOWN))) {
            throw new BusinessException("Vui lòng đợi 60 giây trước khi gửi lại mã",
                    HttpStatus.TOO_MANY_REQUESTS, "OTP_RESEND_COOLDOWN");
        }
        if (increment(key(userId, "sends"), SEND_WINDOW) > MAX_SENDS_PER_WINDOW) {
            throw new BusinessException("Đã gửi quá nhiều mã, vui lòng thử lại sau",
                    HttpStatus.TOO_MANY_REQUESTS, "OTP_SEND_LIMIT");
        }

        String code = String.format("%06d", RANDOM.nextInt(1_000_000));
        redis.delete(key(userId, "attempts"));
        redis.opsForValue().set(key(userId, "code"), hash(userId, code), CODE_TTL);
        try {
            emailService.sendEmailVerificationCode(user.getEmail(), code);
        } catch (RuntimeException e) {
            redis.delete(List.of(key(userId, "code"), key(userId, "cooldown")));
            throw new BusinessException("Không gửi được email, vui lòng thử lại",
                    HttpStatus.SERVICE_UNAVAILABLE, "EMAIL_SEND_FAILED");
        }
    }

    public UserProfileResponse confirm(Long userId, String code) {
        String expected = redis.opsForValue().get(key(userId, "code"));
        if (expected == null) {
            throw new BusinessException("Mã xác minh đã hết hạn, vui lòng gửi lại mã",
                    HttpStatus.BAD_REQUEST, "OTP_EXPIRED");
        }
        // Count before comparing, so parallel guesses cannot exceed the limit.
        if (increment(key(userId, "attempts"), CODE_TTL) > MAX_ATTEMPTS) {
            redis.delete(key(userId, "code"));
            throw new BusinessException("Nhập sai quá nhiều lần, vui lòng gửi lại mã",
                    HttpStatus.TOO_MANY_REQUESTS, "OTP_TOO_MANY_ATTEMPTS");
        }
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                hash(userId, code).getBytes(StandardCharsets.UTF_8))) {
            throw new BusinessException("Mã xác minh không đúng", HttpStatus.BAD_REQUEST, "OTP_INVALID");
        }
        UserProfileResponse verified = userService.markEmailVerified(userId);
        redis.delete(List.of(key(userId, "code"), key(userId, "attempts"), key(userId, "cooldown")));
        return verified;
    }

    private long increment(String key, Duration ttl) {
        Long value = redis.opsForValue().increment(key);
        if (value != null && value == 1L) {
            redis.expire(key, ttl);
        }
        return value == null ? Long.MAX_VALUE : value;
    }

    private static String key(Long userId, String part) {
        return "auth:email_otp:" + userId + ":" + part;
    }

    static String hash(Long userId, String code) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((userId + ":" + code).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
