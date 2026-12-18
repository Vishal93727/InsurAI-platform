package com.insurai.platform.portal.service;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.insurai.platform.security.PlatformSecurityProperties;

@Service
public class PhoneVerificationService {

    private static final Duration CODE_TTL = Duration.ofMinutes(5);
    private static final Duration PROOF_TTL = Duration.ofMinutes(10);
    private static final Duration SEND_COOLDOWN = Duration.ofSeconds(60);
    private static final int MAX_ATTEMPTS = 5;
    private static final Pattern E164_PHONE = Pattern.compile("^\\+[1-9]\\d{7,14}$");
    private static final SecureRandom RANDOM = new SecureRandom();

    private static final DefaultRedisScript<Long> VERIFY_CODE_SCRIPT = new DefaultRedisScript<>("""
            local stored = redis.call('HGET', KEYS[1], 'codeHash')
            if not stored then return -2 end
            if stored == ARGV[1] then
              redis.call('DEL', KEYS[1])
              return 1
            end
            local attempts = redis.call('HINCRBY', KEYS[1], 'attempts', 1)
            if attempts >= tonumber(ARGV[2]) then
              redis.call('DEL', KEYS[1])
              return -1
            end
            return 0
            """, Long.class);

    private static final DefaultRedisScript<Long> CONSUME_PROOF_SCRIPT = new DefaultRedisScript<>("""
            local stored = redis.call('GET', KEYS[1])
            if stored and stored == ARGV[1] then
              redis.call('DEL', KEYS[1])
              return 1
            end
            return 0
            """, Long.class);

    private final StringRedisTemplate redis;
    private final SmsGateway smsGateway;
    private final byte[] hmacSecret;

    public PhoneVerificationService(
            StringRedisTemplate redis,
            SmsGateway smsGateway,
            PlatformSecurityProperties securityProperties) {
        this.redis = redis;
        this.smsGateway = smsGateway;
        this.hmacSecret = securityProperties.jwt().secret().getBytes(StandardCharsets.UTF_8);
    }

    public String sendRegistrationCode(String phoneNumber) {
        return createChallenge("REGISTRATION", null, phoneNumber, false);
    }

    public String sendLoginCode(String email, String phoneNumber, boolean phoneEnrollment) {
        return createChallenge("LOGIN", email, phoneNumber, phoneEnrollment);
    }

    public String verifyRegistrationCode(String challengeId, String code) {
        Challenge challenge = verifyCode(challengeId, code, "REGISTRATION");
        String proof = UUID.randomUUID().toString();
        redis.opsForValue().set(proofKey(proof), challenge.phoneNumber(), PROOF_TTL);
        return proof;
    }

    public LoginVerification verifyLoginCode(String challengeId, String code) {
        Challenge challenge = verifyCode(challengeId, code, "LOGIN");
        return new LoginVerification(
                challenge.email(),
                challenge.phoneNumber(),
                Boolean.parseBoolean(challenge.fields().get("phoneEnrollment")));
    }

    public boolean consumeRegistrationProof(String token, String phoneNumber) {
        if (token == null || token.isBlank()) {
            return false;
        }
        String normalizedPhone = normalizePhoneNumber(phoneNumber);
        Long consumed = redis.execute(
                CONSUME_PROOF_SCRIPT,
                List.of(proofKey(token)),
                normalizedPhone);
        return Long.valueOf(1).equals(consumed);
    }

    public static String normalizePhoneNumber(String phoneNumber) {
        if (phoneNumber == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A mobile number is required.");
        }
        String normalized = phoneNumber.replaceAll("[\\s()-]", "");
        if (!E164_PHONE.matcher(normalized).matches()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Enter a mobile number with its country code, such as +14155552671.");
        }
        return normalized;
    }

    private String createChallenge(String purpose, String email, String phoneNumber, boolean phoneEnrollment) {
        smsGateway.requireConfigured();
        String normalizedPhone = normalizePhoneNumber(phoneNumber);
        String cooldownKey = cooldownKey(normalizedPhone);
        Boolean acquired = redis.opsForValue().setIfAbsent(cooldownKey, "1", SEND_COOLDOWN);
        if (!Boolean.TRUE.equals(acquired)) {
            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "A verification code was sent recently. Please wait before requesting another.");
        }

        String challengeId = UUID.randomUUID().toString();
        String code = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
        String key = challengeKey(challengeId);
        Map<String, String> fields = new HashMap<>();
        fields.put("purpose", purpose);
        fields.put("phoneNumber", normalizedPhone);
        fields.put("codeHash", hashCode(challengeId, code));
        fields.put("attempts", "0");
        fields.put("phoneEnrollment", Boolean.toString(phoneEnrollment));
        if (email != null) {
            fields.put("email", email);
        }

        redis.opsForHash().putAll(key, fields);
        redis.expire(key, CODE_TTL);
        try {
            smsGateway.send(
                    normalizedPhone,
                    "Your InsurAI verification code is " + code + ". It expires in 5 minutes.");
        } catch (RuntimeException exception) {
            redis.delete(key);
            redis.delete(cooldownKey);
            throw exception;
        }
        return challengeId;
    }

    private Challenge verifyCode(String challengeId, String code, String expectedPurpose) {
        if (challengeId == null || code == null || !code.matches("\\d{6}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter the 6-digit verification code.");
        }

        String normalizedId;
        try {
            normalizedId = UUID.fromString(challengeId).toString();
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The verification request has expired.");
        }

        String key = challengeKey(normalizedId);
        Map<Object, Object> rawFields = redis.opsForHash().entries(key);
        if (rawFields.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The verification code has expired.");
        }
        Map<String, String> fields = new HashMap<>();
        rawFields.forEach((field, value) -> fields.put(String.valueOf(field), String.valueOf(value)));
        if (!expectedPurpose.equals(fields.get("purpose"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The verification request is invalid.");
        }

        Long result = redis.execute(
                VERIFY_CODE_SCRIPT,
                List.of(key),
                hashCode(normalizedId, code),
                Integer.toString(MAX_ATTEMPTS));
        if (Long.valueOf(1).equals(result)) {
            return new Challenge(
                    fields.get("purpose"),
                    fields.get("phoneNumber"),
                    fields.get("email"),
                    fields);
        }
        if (Long.valueOf(-1).equals(result)) {
            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "Too many incorrect codes. Request a new verification code.");
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The verification code is invalid or expired.");
    }

    private String hashCode(String challengeId, String code) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(hmacSecret, "HmacSHA256"));
            byte[] digest = mac.doFinal((challengeId + ":" + code).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Unable to protect the verification code.", exception);
        }
    }

    private static String challengeKey(String challengeId) {
        return "phone-otp:challenge:" + challengeId;
    }

    private static String proofKey(String proof) {
        return "phone-otp:proof:" + proof;
    }

    private String cooldownKey(String phoneNumber) {
        return "phone-otp:cooldown:" + hashCode("cooldown", phoneNumber);
    }

    private record Challenge(String purpose, String phoneNumber, String email, Map<String, String> fields) {
    }

    public record LoginVerification(String email, String phoneNumber, boolean phoneEnrollment) {
    }
}
