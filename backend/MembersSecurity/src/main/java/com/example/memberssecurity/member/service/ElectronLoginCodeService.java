package com.example.memberssecurity.member.service;

import com.example.entitycom.entity.member.Members;
import com.example.memberssecurity.member.repository.jpa.MemberRepository;
import com.example.memberssecurity.security.config.jwt.TokenPair;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Pattern;

/*
 * Electron 소셜 로그인 교환 코드 (PKCE S256)
 * 예전에는 jo-gpt://auth?token=…&refreshtoken=… 로 토큰을 주소에 실어 보내서 브라우저 기록·OS 프로토콜 처리 로그에 남았다.
 * 지금은 60초짜리 일회용 코드만 주소에 싣고, Electron 메인 프로세스가 code_verifier와 함께 POST로 바꿔 간다.
 * 코드가 새어도 verifier(Electron 메모리에만 있음)가 없으면 토큰으로 바꿀 수 없다.
 */
@Slf4j
@Service
public class ElectronLoginCodeService {
    private static final String KEY_PREFIX = "ELECTRON_LOGIN_CODE:";
    static final Duration CODE_TTL = Duration.ofSeconds(60);
    // S256 challenge = base64url(SHA-256) = 43자, verifier는 RFC 7636 기준 43~128자
    private static final Pattern CHALLENGE = Pattern.compile("^[A-Za-z0-9_-]{43}$");
    private static final Pattern VERIFIER = Pattern.compile("^[A-Za-z0-9._~-]{43,128}$");
    private static final Pattern CODE = Pattern.compile("^[A-Za-z0-9_-]{43}$");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final RedisTemplate<String, String> redisTemplate;
    private final MemberRepository memberRepository;
    private final RefreshTokenService refreshTokenService;

    public ElectronLoginCodeService(@Qualifier("redisTemplate") RedisTemplate<String, String> redisTemplate,
                                    MemberRepository memberRepository, RefreshTokenService refreshTokenService) {
        this.redisTemplate = redisTemplate;
        this.memberRepository = memberRepository;
        this.refreshTokenService = refreshTokenService;
    }

    public static boolean isValidChallenge(String challenge) {
        return challenge != null && CHALLENGE.matcher(challenge).matches();
    }

    // OAuth 성공 직후: 회원과 challenge를 묶은 일회용 코드 발급 (토큰은 교환 때 발급 → Redis에 토큰을 두지 않음)
    public String issue(Long memberKey, String codeChallenge) {
        if (!isValidChallenge(codeChallenge)) throw new IllegalArgumentException("code_challenge 형식 오류");
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String code = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        redisTemplate.opsForValue().set(KEY_PREFIX + code, memberKey + ":" + codeChallenge, CODE_TTL);
        return code;
    }

    // 코드는 GETDEL로 꺼내 한 번만 쓸 수 있다. verifier가 틀려도 코드는 이미 지워져 재시도 불가
    public Optional<TokenPair> exchange(String code, String codeVerifier) {
        if (code == null || codeVerifier == null || !CODE.matcher(code).matches() || !VERIFIER.matcher(codeVerifier).matches()) {
            return Optional.empty();
        }
        String stored = redisTemplate.opsForValue().getAndDelete(KEY_PREFIX + code);
        if (stored == null) return Optional.empty();   // 만료·이미 사용·없는 코드

        int sep = stored.indexOf(':');
        Long memberKey = Long.valueOf(stored.substring(0, sep));
        String challenge = stored.substring(sep + 1);
        if (!MessageDigest.isEqual(s256(codeVerifier).getBytes(StandardCharsets.US_ASCII), challenge.getBytes(StandardCharsets.US_ASCII))) {
            log.warn("Electron 로그인 코드 verifier 불일치 memberKey={}", memberKey);
            return Optional.empty();
        }
        Members member = memberRepository.findById(memberKey).orElse(null);
        if (member == null) return Optional.empty();
        return Optional.of(refreshTokenService.issue(memberKey, member.getRole()));
    }

    static String s256(String verifier) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
