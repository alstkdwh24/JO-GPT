package com.example.memberssecurity.member.service;

import com.example.entitycom.entity.connect.ConnectedAccounts;
import com.example.entitycom.entity.member.Members;
import com.example.memberssecurity.member.repository.jpa.ConnectedAccountsRepository;
import com.example.memberssecurity.member.repository.jpa.MemberRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/*
 * Google 계정 연결(Gmail·Calendar 호출용 토큰 저장)
 *
 * 연결 흐름: /connect/google → google-connect OAuth2 → OAuth2LoginSuccessHandler.handleGoogleConnect
 * 어느 회원이 연결을 시작했는지는 Redis에 랜덤 ID로 묶어 둔다. 예전처럼 memberKey를 쿠키 값에 그대로
 * 넣으면 쿠키만 바꿔서 남의 회원에 내 Google 계정을 붙일 수 있었다.
 */
@Service
public class ConnectedAccountsService {

    public static final String PENDING_COOKIE = "connect_req";
    public static final Duration PENDING_TTL = Duration.ofSeconds(180);
    private static final String PENDING_PREFIX = "CONNECT_REQ:";

    // JO_GPT_PROGRAM GoogleApiService.redisKey()와 같은 키 — 연동 해제 시 캐시된 Google 토큰도 지운다
    private static final String GOOGLE_TOKEN_CACHE_PREFIX = "google:token:";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final ConnectedAccountsRepository connectedAccountsRepository;
    private final MemberRepository memberRepository;
    private final RedisTemplate<String, String> redisTemplate;

    public ConnectedAccountsService(ConnectedAccountsRepository connectedAccountsRepository,
                                    MemberRepository memberRepository,
                                    @Qualifier("redisTemplate") RedisTemplate<String, String> redisTemplate) {
        this.connectedAccountsRepository = connectedAccountsRepository;
        this.memberRepository = memberRepository;
        this.redisTemplate = redisTemplate;
    }

    // 연결 시작 — 랜덤 ID를 만들어 memberKey와 묶어 두고, 그 ID를 쿠키로 내려보낸다
    public String startPending(Long memberKey) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String id = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        redisTemplate.opsForValue().set(PENDING_PREFIX + id, String.valueOf(memberKey), PENDING_TTL);
        return id;
    }

    // 연결 완료 — 꺼내면서 바로 지워서 같은 ID를 다시 쓰지 못하게 한다
    public Long consumePending(String id) {
        if (id == null || id.isBlank()) return null;
        String memberKey = redisTemplate.opsForValue().getAndDelete(PENDING_PREFIX + id);
        return memberKey == null ? null : Long.parseLong(memberKey);
    }

    @Transactional
    public void saveOrUpdate(Long memberKey, String provider, String email,
                             String accessToken, String refreshToken, LocalDateTime tokenExpiry) {
        Members member = memberRepository.findByMemberKey(memberKey)
                .orElseThrow(() -> new IllegalStateException("Member not found with key: " + memberKey));

        connectedAccountsRepository.findByMember_MemberKeyAndProvider(memberKey, provider)
                .ifPresentOrElse(
                        // refresh_token은 Google이 다시 안 줄 수도 있으니 없으면 기존 값 유지
                        account -> account.updateTokens(accessToken,
                                refreshToken != null ? refreshToken : account.getRefreshToken(), tokenExpiry),
                        () -> connectedAccountsRepository.save(ConnectedAccounts.builder()
                                .member(member)
                                .provider(provider)
                                .providerEmail(email)
                                .accessToken(accessToken)
                                .refreshToken(refreshToken)
                                .tokenExpiry(tokenExpiry)
                                .build()));

        // 이전 토큰이 캐시돼 있으면 새 토큰을 쓰도록 비운다
        redisTemplate.delete(GOOGLE_TOKEN_CACHE_PREFIX + memberKey);
    }

    @Transactional(readOnly = true)
    public List<Map<String, String>> getList(Long memberKey) {
        return connectedAccountsRepository.findAllByMember_MemberKey(memberKey)
                .stream()
                .map(a -> Map.of(
                        "accountKey", String.valueOf(a.getAccountKey()),
                        "provider", a.getProvider(),
                        "providerEmail", a.getProviderEmail() != null ? a.getProviderEmail() : ""
                ))
                .toList();
    }

    // 본인 계정만 해제 가능. 없거나 남의 계정이면 false
    @Transactional
    public boolean disconnect(Long memberKey, Long accountKey) {
        return connectedAccountsRepository.findByAccountKeyAndMember_MemberKey(accountKey, memberKey)
                .map(account -> {
                    connectedAccountsRepository.delete(account);
                    redisTemplate.delete(GOOGLE_TOKEN_CACHE_PREFIX + memberKey);
                    return true;
                })
                .orElse(false);
    }
}
