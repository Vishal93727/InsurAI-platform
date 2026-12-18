package com.insurai.platform.portal.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.web.server.ResponseStatusException;

import com.insurai.platform.security.PlatformSecurityProperties;

@ExtendWith(MockitoExtension.class)
class PhoneVerificationServiceTest {

    private static final Pattern CODE_IN_MESSAGE = Pattern.compile("code is (\\d{6})");

    @Mock
    private StringRedisTemplate redis;

    @Mock
    private SmsGateway smsGateway;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Mock
    private HashOperations<String, Object, Object> hashOperations;

    private PhoneVerificationService service;

    @BeforeEach
    void setUp() {
        service = new PhoneVerificationService(redis, smsGateway, securityProperties());
    }

    @Test
    void sendsNormalizedRegistrationCodeAndStoresOnlyItsHash() {
        when(redis.opsForValue()).thenReturn(valueOperations);
        when(redis.opsForHash()).thenReturn(hashOperations);
        when(valueOperations.setIfAbsent(anyString(), eq("1"), eq(Duration.ofSeconds(60))))
                .thenReturn(true);

        String challengeId = service.sendRegistrationCode("+1 (415) 555-2671");

        assertTrue(challengeId.matches(
                "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"));

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(smsGateway).send(eq("+14155552671"), message.capture());
        Matcher code = CODE_IN_MESSAGE.matcher(message.getValue());
        assertTrue(code.find());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> fields = ArgumentCaptor.forClass(Map.class);
        verify(hashOperations).putAll(anyString(), fields.capture());
        assertEquals("REGISTRATION", fields.getValue().get("purpose"));
        assertEquals("+14155552671", fields.getValue().get("phoneNumber"));
        assertTrue(fields.getValue().get("codeHash").matches("[0-9a-f]{64}"));
        assertNotEquals(code.group(1), fields.getValue().get("codeHash"));
        verify(redis).expire(anyString(), eq(Duration.ofMinutes(5)));
    }

    @Test
    void rejectsAnotherCodeRequestDuringTheCooldown() {
        when(redis.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(anyString(), eq("1"), eq(Duration.ofSeconds(60))))
                .thenReturn(false);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.sendRegistrationCode("+14155552671"));

        assertEquals(429, exception.getStatusCode().value());
        verify(smsGateway, never()).send(anyString(), anyString());
    }

    @Test
    void requiresAnE164MobileNumber() {
        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> service.sendRegistrationCode("4155552671"));

        assertEquals(400, exception.getStatusCode().value());
        verify(valueOperations, never()).setIfAbsent(anyString(), anyString(), eq(Duration.ofSeconds(60)));
    }

    private static PlatformSecurityProperties securityProperties() {
        return new PlatformSecurityProperties(
                new PlatformSecurityProperties.JwtSettings(
                        "test-secret-with-at-least-thirty-two-characters",
                        Duration.ofHours(1),
                        "test-issuer"),
                new PlatformSecurityProperties.AdminAccount("admin@example.test", "SecurePassword1"),
                List.of(),
                false);
    }
}
