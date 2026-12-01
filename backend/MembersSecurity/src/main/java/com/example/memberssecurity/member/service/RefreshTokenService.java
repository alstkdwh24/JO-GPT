package com.example.memberssecurity.member.service;

import com.example.entitycom.entity.member.Members;
import com.example.entitycom.enums.Role;
import com.example.memberssecurity.member.repository.jpa.MemberRepository;
import com.example.memberssecurity.security.config.jwt.JWTUtils;
import com.example.memberssecurity.security.config.jwt.TokenPair;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;

@Slf4j
@Service
public class RefreshTokenService {
    // 키를 회원 + 계열(familyId: 로그인 한 번 = 기기·세션 하나)로 나눔.
    // 예전에는 REFRESH_TOKEN:{memberKey} 하나라서 두 번째 기기 로그인이 첫 기기 토큰을 덮어쓰고,
    // 첫 기기가 회전을 시도하면 재사용 의심(0)으로 판정돼 모든 세션이 지워졌다.
    private static final String KEY_PREFIX = "REFRESH_TOKEN:";
    private static final String PREV_PREFIX = "REFRESH_TOKEN_PREV:";
    // 회원별 계열 목록 (ZSET, score = 마지막 발급·회전 시각 ms) → 상한 정리·전체 로그아웃용
    private static final String FAMILIES_PREFIX = "REFRESH_FAMILIES:";
    // 회원당 동시에 유지하는 로그인(기기) 수. 넘으면 가장 오래 안 쓴 계열부터 폐기
    static final int MAX_FAMILIES = 10;
    // 탭 여러 개, 여러 서비스 동시 호출 등으로 같은 refresh가 동시에 들어올 때의 유예
    private static final Duration GRACE = Duration.ofSeconds(10);
    private static final SecureRandom RANDOM = new SecureRandom();


    // 1: 정상 회전 / 2: 방금 회전된 직전 토큰 (유예) / 0: 재사용 의심
    // 정상 회전이면 계열 목록의 시각도 갱신(오래 안 쓴 계열부터 정리하기 위해)
    private static final RedisScript<Long> ROTATE_SCRIPT = new DefaultRedisScript<>("""
            local current = redis.call('GET', KEYS[1])
            if current == ARGV[1] then
                redis.call('SET', KEYS[1], ARGV[2], 'PX', ARGV[3])
                redis.call('SET', KEYS[2], ARGV[1], 'PX', ARGV[4])
                redis.call('ZADD', KEYS[3], ARGV[6], ARGV[5])
                redis.call('PEXPIRE', KEYS[3], ARGV[3])
                return 1
            end
            if redis.call('GET', KEYS[2]) == ARGV[1] then
                return 2
            end
            return 0
            """, Long.class);

    private final JWTUtils jwtUtils;
    private final RedisTemplate<String, String> redisTemplate;
    private final MemberRepository memberRepository;

    public RefreshTokenService(JWTUtils jwtUtils, @Qualifier("redisTemplate") RedisTemplate<String, String> redisTemplate, MemberRepository memberRepository) {
        this.jwtUtils = jwtUtils;
        this.redisTemplate = redisTemplate;
        this.memberRepository = memberRepository;
    }

    // 로그인 성공 시 (일반 소셜 Electron 공통) - 로그인마다 새 계열을 만든다
    public TokenPair issue(Long memberKey, Role role) {
        String familyId = newFamilyId();
        String accessToken = jwtUtils.createAccessToken(memberKey, role, familyId);
        String refreshToken = jwtUtils.createRefreshToken(memberKey, role, familyId);
        redisTemplate.opsForValue().set(refreshKey(memberKey, familyId), refreshToken, JWTUtils.REFRESH_TTL);
        registerFamily(memberKey, familyId);
        return new TokenPair(accessToken, refreshToken);
    }

    public Optional<TokenPair> rotate(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) return Optional.empty();

        Long memberKey;
        String familyId;
        try {
            Claims claims = jwtUtils.parse(refreshToken, JWTUtils.TYPE_REFRESH);
            memberKey = JWTUtils.memberKey(claims);
            familyId = JWTUtils.familyId(claims);
        } catch (JwtException | IllegalArgumentException e) {
            return Optional.empty();
        }
        if (memberKey == null) return Optional.empty();
        if (familyId == null) {
            // 계열 도입 전에 발급된 토큰: 저장 위치가 바뀌어 대조할 수 없으므로 다시 로그인하게 함 (배포 후 한 번)
            deleteLegacy(memberKey);
            return Optional.empty();
        }

        Members member = memberRepository.findById(memberKey).orElse(null);
        if (member == null) {
            revokeAll(memberKey);
            return Optional.empty();
        }
        String newAccess = jwtUtils.createAccessToken(memberKey, member.getRole(), familyId);
        String newRefresh = jwtUtils.createRefreshToken(memberKey, member.getRole(), familyId);

        Long result = redisTemplate.execute(ROTATE_SCRIPT,
                List.of(refreshKey(memberKey, familyId), prevKey(memberKey, familyId), familiesKey(memberKey)),
                refreshToken, newRefresh, String.valueOf(JWTUtils.REFRESH_TTL.toMillis()), String.valueOf(GRACE.toMillis()),
                familyId, String.valueOf(System.currentTimeMillis()));

        if (result != null && result == 1L) return Optional.of(new TokenPair(newAccess, newRefresh));
        if (result != null && result == 2L) return Optional.of(new TokenPair(newAccess, null));

        // 이미 폐기된 refresh가 다시 옴 = 탈취 의심 -> 그 계열(기기)만 폐기. 다른 기기 로그인은 유지
        // (로그아웃·상한 정리로 지워진 계열의 토큰이 다시 와도 여기로 옴)
        log.warn("폐기된 refresh token 재사용 감지 memberKey={} familyId={}", memberKey, familyId);
        revokeFamily(memberKey, familyId);
        return Optional.empty();
    }

    public void revokeFamily(Long memberKey, String familyId) {
        redisTemplate.delete(List.of(refreshKey(memberKey, familyId), prevKey(memberKey, familyId)));
        redisTemplate.opsForZSet().remove(familiesKey(memberKey), familyId);
    }

    // 모든 기기 로그아웃 (회원이 없어졌을 때 등). KEYS 패턴 검색 대신 계열 목록으로 지움
    public void revokeAll(Long memberKey) {
        Set<String> families = redisTemplate.opsForZSet().range(familiesKey(memberKey), 0, -1);
        List<String> keys = new ArrayList<>();
        if (families != null) {
            for (String familyId : families) {
                keys.add(refreshKey(memberKey, familyId));
                keys.add(prevKey(memberKey, familyId));
            }
        }
        keys.add(familiesKey(memberKey));
        keys.add(KEY_PREFIX + memberKey);   // 계열 도입 전 키
        keys.add(PREV_PREFIX + memberKey);
        redisTemplate.delete(keys);
    }

    /* 로그아웃: access는 jti 블랙리스트(남은 수명 동안), refresh는 그 계열(이 기기)만 Redis에서 삭제 → 둘 다 즉시 무효 */
    public void revoke(String accessToken, String refreshToken) {
        Claims claims = null;
        if (accessToken != null) {
            try {
                claims = jwtUtils.parse(accessToken, JWTUtils.TYPE_ACCESS);
                jwtUtils.blacklist(claims);
            } catch (ExpiredJwtException e) {
                claims = e.getClaims(); // 이미 만료된 access는 블랙리스트 불필요
            } catch (JwtException | IllegalArgumentException ignored) {
            }
        }
        if ((claims == null || JWTUtils.familyId(claims) == null) && refreshToken != null) {
            try {
                claims = jwtUtils.parse(refreshToken, JWTUtils.TYPE_REFRESH);
            } catch (JwtException | IllegalArgumentException ignored) {
            }
        }
        if (claims == null) return;
        Long memberKey = JWTUtils.memberKey(claims);
        if (memberKey == null) return;
        String familyId = JWTUtils.familyId(claims);
        if (familyId != null) {
            revokeFamily(memberKey, familyId);
        } else {
            deleteLegacy(memberKey);
        }
    }

    private void registerFamily(Long memberKey, String familyId) {
        String familiesKey = familiesKey(memberKey);
        ZSetOperations<String, String> zset = redisTemplate.opsForZSet();
        long now = System.currentTimeMillis();
        zset.add(familiesKey, familyId, now);
        // 회전 없이 14일이 지난 계열은 refresh 키가 이미 만료됐으므로 목록에서도 뺌
        zset.removeRangeByScore(familiesKey, 0, now - JWTUtils.REFRESH_TTL.toMillis());
        redisTemplate.expire(familiesKey, JWTUtils.REFRESH_TTL);

        Long size = zset.zCard(familiesKey);
        if (size == null || size <= MAX_FAMILIES) return;
        // 상한 초과: 가장 오래 안 쓴 계열부터 폐기 (방금 만든 계열은 score가 가장 커서 보통 대상이 아님)
        Set<String> oldest = zset.range(familiesKey, 0, size - MAX_FAMILIES - 1);
        if (oldest == null) return;
        for (String old : oldest) {
            if (!old.equals(familyId)) revokeFamily(memberKey, old);
        }
    }

    private void deleteLegacy(Long memberKey) {
        redisTemplate.delete(List.of(KEY_PREFIX + memberKey, PREV_PREFIX + memberKey));
    }

    // 128비트 무작위 값 (URL-safe, Redis 키·JWT 클레임에 그대로 사용)
    private static String newFamilyId() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String refreshKey(Long memberKey, String familyId) {
        return KEY_PREFIX + memberKey + ":" + familyId;
    }

    static String prevKey(Long memberKey, String familyId) {
        return PREV_PREFIX + memberKey + ":" + familyId;
    }

    static String familiesKey(Long memberKey) {
        return FAMILIES_PREFIX + memberKey;
    }
}
