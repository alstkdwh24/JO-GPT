package com.example.memberssecurity.member.service;

import com.example.entitycom.entity.member.Members;
import com.example.entitycom.enums.Role;
import com.example.memberssecurity.member.repository.jpa.MemberRepository;
import com.example.memberssecurity.security.config.jwt.JWTUtils;
import com.example.memberssecurity.security.config.jwt.TokenPair;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * refresh 키를 기기(계열) 단위로 나눈 뒤의 동작.
 * Lua 스크립트 자체는 Redis 없이 실행할 수 없어서, 스크립트 결과(1/2/0)를 정해 두고 서비스가 어떤 키를 다루는지 본다.
 */
class RefreshTokenServiceTest {

    // 테스트 전용 서명 키(32바이트 이상). 운영 비밀값이 아니다.
    private static final String TEST_KEY = "test-only-signing-key-0123456789abcdef";
    private static final long MEMBER = 1L;

    private RedisTemplate<String, String> redis;
    private ValueOperations<String, String> ops;
    private ZSetOperations<String, String> zset;
    private JWTUtils jwtUtils;
    private RefreshTokenService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(RedisTemplate.class);
        ops = mock(ValueOperations.class);
        zset = mock(ZSetOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(redis.opsForZSet()).thenReturn(zset);
        when(zset.zCard(anyString())).thenReturn(1L);
        jwtUtils = new JWTUtils(TEST_KEY, redis);

        MemberRepository memberRepository = mock(MemberRepository.class);
        when(memberRepository.findById(MEMBER)).thenReturn(Optional.of(
                Members.builder().memberKey(MEMBER).memberId("m1").role(Role.ROLE_USER).build()));
        service = new RefreshTokenService(jwtUtils, redis, memberRepository);
    }

    @Test
    void 두_기기에서_로그인하면_서로_다른_키에_저장돼_덮어쓰지_않는다() {
        TokenPair pc = service.issue(MEMBER, Role.ROLE_USER);
        TokenPair phone = service.issue(MEMBER, Role.ROLE_USER);

        String pcFamily = familyOf(pc.refreshToken());
        String phoneFamily = familyOf(phone.refreshToken());
        assertThat(pcFamily).isNotBlank().isNotEqualTo(phoneFamily);
        // access에도 같은 계열이 들어가 있어야 access만으로 로그아웃할 수 있다
        assertThat(JWTUtils.familyId(jwtUtils.parse(pc.accessToken(), JWTUtils.TYPE_ACCESS))).isEqualTo(pcFamily);

        verify(ops).set("REFRESH_TOKEN:1:" + pcFamily, pc.refreshToken(), JWTUtils.REFRESH_TTL);
        verify(ops).set("REFRESH_TOKEN:1:" + phoneFamily, phone.refreshToken(), JWTUtils.REFRESH_TTL);
        verify(ops, never()).set(eq("REFRESH_TOKEN:1"), anyString(), any(Duration.class));
        verify(zset).add(eq("REFRESH_FAMILIES:1"), eq(pcFamily), anyDouble());
        verify(zset).add(eq("REFRESH_FAMILIES:1"), eq(phoneFamily), anyDouble());
    }

    @Test
    void 정상_회전은_같은_계열의_키로_스크립트를_실행하고_계열을_유지한다() {
        TokenPair pc = service.issue(MEMBER, Role.ROLE_USER);
        String family = familyOf(pc.refreshToken());
        scriptReturns(1L);

        Optional<TokenPair> rotated = service.rotate(pc.refreshToken());

        assertThat(rotated).isPresent();
        assertThat(familyOf(rotated.get().refreshToken())).isEqualTo(family);
        assertThat(scriptKeys()).containsExactly(
                "REFRESH_TOKEN:1:" + family, "REFRESH_TOKEN_PREV:1:" + family, "REFRESH_FAMILIES:1");
        verify(redis, never()).delete(anyCollection());
    }

    @Test
    void 유예_시간_안의_직전_토큰은_access만_새로_준다() {
        TokenPair pc = service.issue(MEMBER, Role.ROLE_USER);
        scriptReturns(2L);

        Optional<TokenPair> rotated = service.rotate(pc.refreshToken());

        assertThat(rotated).isPresent();
        assertThat(rotated.get().refreshToken()).isNull();
        assertThat(rotated.get().accessToken()).isNotBlank();
    }

    @Test
    @SuppressWarnings("unchecked")
    void 재사용이_감지되면_그_계열만_지우고_다른_기기는_남긴다() {
        TokenPair pc = service.issue(MEMBER, Role.ROLE_USER);
        TokenPair phone = service.issue(MEMBER, Role.ROLE_USER);
        String pcFamily = familyOf(pc.refreshToken());
        String phoneFamily = familyOf(phone.refreshToken());
        scriptReturns(0L);

        assertThat(service.rotate(pc.refreshToken())).isEmpty();

        ArgumentCaptor<Collection<String>> deleted = ArgumentCaptor.forClass(Collection.class);
        verify(redis).delete(deleted.capture());
        assertThat(deleted.getValue()).containsExactlyInAnyOrder(
                "REFRESH_TOKEN:1:" + pcFamily, "REFRESH_TOKEN_PREV:1:" + pcFamily);
        verify(zset).remove("REFRESH_FAMILIES:1", pcFamily);
        verify(zset, never()).remove("REFRESH_FAMILIES:1", phoneFamily);
    }

    @Test
    @SuppressWarnings("unchecked")
    void 계열이_없는_예전_토큰은_회전하지_않고_다시_로그인하게_한다() {
        String legacy = Jwts.builder()
                .id("legacy-jti")
                .claim("memberId", MEMBER)
                .claim("role", Role.ROLE_USER.name())
                .claim("type", JWTUtils.TYPE_REFRESH)
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(Keys.hmacShaKeyFor(TEST_KEY.getBytes(StandardCharsets.UTF_8)))
                .compact();

        assertThat(service.rotate(legacy)).isEmpty();

        verify(redis, never()).execute(any(RedisScript.class), anyList(), any(Object[].class));
        ArgumentCaptor<Collection<String>> deleted = ArgumentCaptor.forClass(Collection.class);
        verify(redis).delete(deleted.capture());
        assertThat(deleted.getValue()).containsExactlyInAnyOrder("REFRESH_TOKEN:1", "REFRESH_TOKEN_PREV:1");
    }

    @Test
    @SuppressWarnings("unchecked")
    void 계열이_상한을_넘으면_가장_오래된_계열을_지운다() {
        when(zset.zCard("REFRESH_FAMILIES:1")).thenReturn((long) RefreshTokenService.MAX_FAMILIES + 1);
        when(zset.range("REFRESH_FAMILIES:1", 0, 0)).thenReturn(Set.of("oldest"));

        service.issue(MEMBER, Role.ROLE_USER);

        ArgumentCaptor<Collection<String>> deleted = ArgumentCaptor.forClass(Collection.class);
        verify(redis).delete(deleted.capture());
        assertThat(deleted.getValue()).containsExactlyInAnyOrder("REFRESH_TOKEN:1:oldest", "REFRESH_TOKEN_PREV:1:oldest");
        verify(zset).remove("REFRESH_FAMILIES:1", "oldest");
        verify(redis).expire("REFRESH_FAMILIES:1", JWTUtils.REFRESH_TTL);
    }

    @Test
    @SuppressWarnings("unchecked")
    void 로그아웃은_access만_있어도_그_기기_계열만_지운다() {
        TokenPair pc = service.issue(MEMBER, Role.ROLE_USER);
        String family = familyOf(pc.refreshToken());

        service.revoke(pc.accessToken(), null);

        verify(ops).set(startsWith("BLACKLIST:"), eq("logout"), anyLong(), any());
        ArgumentCaptor<Collection<String>> deleted = ArgumentCaptor.forClass(Collection.class);
        verify(redis).delete(deleted.capture());
        assertThat(deleted.getValue()).containsExactlyInAnyOrder(
                "REFRESH_TOKEN:1:" + family, "REFRESH_TOKEN_PREV:1:" + family);
        verify(zset).remove("REFRESH_FAMILIES:1", family);
    }

    @Test
    @SuppressWarnings("unchecked")
    void 전체_로그아웃은_목록의_모든_계열과_예전_키를_지운다() {
        when(zset.range("REFRESH_FAMILIES:1", 0, -1)).thenReturn(Set.of("a", "b"));

        service.revokeAll(MEMBER);

        ArgumentCaptor<Collection<String>> deleted = ArgumentCaptor.forClass(Collection.class);
        verify(redis).delete(deleted.capture());
        assertThat(deleted.getValue()).containsExactlyInAnyOrder(
                "REFRESH_TOKEN:1:a", "REFRESH_TOKEN_PREV:1:a", "REFRESH_TOKEN:1:b", "REFRESH_TOKEN_PREV:1:b",
                "REFRESH_FAMILIES:1", "REFRESH_TOKEN:1", "REFRESH_TOKEN_PREV:1");
    }

    private String familyOf(String refreshToken) {
        Claims claims = jwtUtils.parse(refreshToken, JWTUtils.TYPE_REFRESH);
        return JWTUtils.familyId(claims);
    }

    @SuppressWarnings("unchecked")
    private void scriptReturns(Long result) {
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenReturn(result);
    }

    @SuppressWarnings("unchecked")
    private List<String> scriptKeys() {
        ArgumentCaptor<List<String>> keys = ArgumentCaptor.forClass(List.class);
        verify(redis).execute(any(RedisScript.class), keys.capture(), any(Object[].class));
        return keys.getValue();
    }
}
