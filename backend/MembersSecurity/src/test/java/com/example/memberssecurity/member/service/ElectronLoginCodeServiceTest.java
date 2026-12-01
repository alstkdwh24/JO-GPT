package com.example.memberssecurity.member.service;

import com.example.entitycom.entity.member.Members;
import com.example.entitycom.enums.Role;
import com.example.memberssecurity.member.repository.jpa.MemberRepository;
import com.example.memberssecurity.security.config.jwt.TokenPair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ElectronLoginCodeServiceTest {

    // challenge는 openssl로 따로 계산한 값: printf %s VERIFIER | openssl dgst -sha256 -binary | base64url
    private static final String VERIFIER = "dBjftJeZ4CVP-mJ92K1ZY4jW8QIzA7Ws4qrMsGLy6IA";
    private static final String CHALLENGE = "5KhZXihBqe24T0ZlP4MfnAP5LBoM-3F8r5l_IDOxWt0";

    private ValueOperations<String, String> ops;
    private RefreshTokenService refreshTokenService;
    private ElectronLoginCodeService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        RedisTemplate<String, String> redis = mock(RedisTemplate.class);
        ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        MemberRepository memberRepository = mock(MemberRepository.class);
        when(memberRepository.findById(7L)).thenReturn(Optional.of(
                Members.builder().memberKey(7L).memberId("m7").role(Role.ROLE_USER).build()));
        refreshTokenService = mock(RefreshTokenService.class);
        when(refreshTokenService.issue(7L, Role.ROLE_USER)).thenReturn(new TokenPair("access", "refresh"));
        service = new ElectronLoginCodeService(redis, memberRepository, refreshTokenService);
    }

    @Test
    void S256_계산이_openssl_결과와_같다() {
        assertThat(ElectronLoginCodeService.s256(VERIFIER)).isEqualTo(CHALLENGE);
    }

    @Test
    void 코드는_32바이트_무작위이고_60초_뒤_만료되며_토큰은_저장하지_않는다() {
        String code = service.issue(7L, CHALLENGE);

        assertThat(code).matches("[A-Za-z0-9_-]{43}");
        ArgumentCaptor<String> value = ArgumentCaptor.forClass(String.class);
        verify(ops).set(eq("ELECTRON_LOGIN_CODE:" + code), value.capture(), eq(Duration.ofSeconds(60)));
        assertThat(value.getValue()).isEqualTo("7:" + CHALLENGE);
        verifyNoInteractions(refreshTokenService);
        assertThat(service.issue(7L, CHALLENGE)).isNotEqualTo(code);
    }

    @Test
    void 맞는_verifier면_GETDEL로_꺼내_토큰을_발급한다() {
        String code = "A".repeat(43);
        when(ops.getAndDelete("ELECTRON_LOGIN_CODE:" + code)).thenReturn("7:" + CHALLENGE);

        Optional<TokenPair> tokens = service.exchange(code, VERIFIER);

        assertThat(tokens).contains(new TokenPair("access", "refresh"));
        verify(ops).getAndDelete("ELECTRON_LOGIN_CODE:" + code);
        verify(ops, never()).get(anyString());
    }

    @Test
    void verifier가_틀리면_토큰을_주지_않고_코드는_이미_지워져_재시도할_수_없다() {
        String code = "B".repeat(43);
        when(ops.getAndDelete("ELECTRON_LOGIN_CODE:" + code)).thenReturn("7:" + CHALLENGE).thenReturn(null);

        assertThat(service.exchange(code, "x".repeat(43))).isEmpty();
        assertThat(service.exchange(code, VERIFIER)).isEmpty();   // 두 번째는 코드가 없음
        verifyNoInteractions(refreshTokenService);
    }

    @Test
    void 형식이_틀린_코드나_verifier는_Redis를_보지_않고_거절한다() {
        assertThat(service.exchange(null, VERIFIER)).isEmpty();
        assertThat(service.exchange("short", VERIFIER)).isEmpty();
        assertThat(service.exchange("C".repeat(43), "too-short")).isEmpty();
        assertThat(service.exchange("C".repeat(43), null)).isEmpty();
        verifyNoInteractions(ops);
    }
}
