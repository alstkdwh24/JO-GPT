package com.example.memberssecurity.security.config.handler;

import com.example.entitycom.entity.member.Members;
import com.example.memberssecurity.member.service.ConnectedAccountsService;
import com.example.memberssecurity.member.service.MemberService;
import com.example.memberssecurity.member.service.ElectronLoginCodeService;
import com.example.memberssecurity.member.service.RefreshTokenService;
import com.example.memberssecurity.security.config.filter.ClientTypeFilter;
import com.example.memberssecurity.security.config.dto.social.dto.*;
import com.example.memberssecurity.security.config.jwt.JWTUtils;
import com.example.memberssecurity.security.config.jwt.TokenCookies;
import com.example.memberssecurity.security.config.jwt.TokenPair;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;

@Component
@RequiredArgsConstructor
@Slf4j
public class OAuth2LoginSuccessHandler implements AuthenticationSuccessHandler {

    public static final String GOOGLE_CONNECT = "google-connect";

    private final JWTUtils jwtUtils;
    private final MemberService memberService;
    private final RefreshTokenService refreshTokenService;
    private final TokenCookies tokenCookies;
    private final ElectronLoginCodeService electronLoginCodeService;
    private final ConnectedAccountsService connectedAccountsService;
    private final OAuth2AuthorizedClientService authorizedClientService;

    @Value("${spring.frontend.url}")
    private String frontendUrl;

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response,
            Authentication authentication) throws IOException, ServletException {

        log.debug("Authentication success: {}", authentication);
        if (!(authentication instanceof OAuth2AuthenticationToken oauthToken)) {
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Invalid authentication type");
            return;
        }

        // Google 계정 연결(Gmail·Calendar 토큰 저장)은 로그인이 아니라 기존 회원에 붙이는 흐름
        if (GOOGLE_CONNECT.equals(oauthToken.getAuthorizedClientRegistrationId())) {
            handleGoogleConnect(request, response, oauthToken);
            return;
        }

        SocialUserInfo userInfo = getSocialUserInfo(oauthToken);
        MemberService.OAuthResult result;
        try {
            result = memberService.upsertOAuthUser(userInfo);
        } catch (DataIntegrityViolationException e) {
            // 같은 계정의 동시 첫 로그인: 다른 요청이 먼저 가입시켰으므로 한 번 더 조회하면 기존 회원으로 처리됨
            log.info("OAuth 가입 유니크 충돌(동시 첫 로그인 추정), 기존 회원으로 다시 조회");
            try {
                result = memberService.upsertOAuthUser(userInfo);
            } catch (DataIntegrityViolationException retryFail) {
                response.sendError(HttpServletResponse.SC_CONFLICT, "이미 처리 중인 가입 요청입니다. 다시 로그인해 주세요.");
                return;
            }
        }
        Members member = result.member();
        log.debug("OAuth2 로그인 성공: member={}, isNew={}", member, result.isNew());

        String tempMemberId = userInfo.getProvider() + "_" + userInfo.getProviderId();
        boolean needsNickname = result.isNew() || tempMemberId.equals(result.member().getNickname());

        HttpSession session = request.getSession();
        boolean isElectron = "electron".equals(session.getAttribute(ClientTypeFilter.ATTR_CLIENT));
        String codeChallenge = (String) session.getAttribute(ClientTypeFilter.ATTR_CODE_CHALLENGE);
        session.removeAttribute(ClientTypeFilter.ATTR_CLIENT);
        session.removeAttribute(ClientTypeFilter.ATTR_CODE_CHALLENGE);

        String redirectUrl;
        if (isElectron) {
            // 토큰을 주소에 싣지 않음: 60초 일회용 코드만 보내고, Electron이 verifier와 함께 POST /login/electron/exchange로 바꿈
            if (!ElectronLoginCodeService.isValidChallenge(codeChallenge)) {
                response.sendRedirect("jo-gpt://auth?error=invalid_request");
                return;
            }
            redirectUrl = "jo-gpt://auth?code=" + electronLoginCodeService.issue(member.getMemberKey(), codeChallenge);
            if (needsNickname) {
                redirectUrl += "&needsNickname=true";
                if ("naver".equals(userInfo.getProvider())) {
                    String suggested = userInfo.getSuggestedNickname();
                    if (suggested != null && !suggested.isBlank()) {
                        redirectUrl += "&socialNickname=" + URLEncoder.encode(suggested, StandardCharsets.UTF_8);
                    }
                }
            }
        } else {
            // access 30분 + refresh 14일(Redis 저장·회전)
            TokenPair tokens = refreshTokenService.issue(member.getMemberKey(), member.getRole());
            tokenCookies.write(response, tokens);
            redirectUrl = frontendUrl + (needsNickname ? "?needsNickname=true" : "");
            if (needsNickname) {
                redirectUrl += "&needsNickname=true";
                if ("naver".equals(userInfo.getProvider())) {
                    String suggested = userInfo.getSuggestedNickname();
                    if (suggested != null && !suggested.isBlank()) {
                        redirectUrl += "&socialNickname=" + URLEncoder.encode(suggested, StandardCharsets.UTF_8);
                    }
                }
            }
        }
        response.sendRedirect(redirectUrl);
        log.debug("OAuth2 로그인 후 리다이렉트 electron={}", isElectron); // 토큰·코드는 로그에 남기지 않음
    }

    private void handleGoogleConnect(HttpServletRequest request, HttpServletResponse response,
                                     OAuth2AuthenticationToken oauthToken) throws IOException {
        // /connect/google 에서 내려준 랜덤 ID로 연결을 시작한 회원을 찾는다(한 번 쓰면 삭제)
        Long memberKey = connectedAccountsService.consumePending(readCookie(request, ConnectedAccountsService.PENDING_COOKIE));
        response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(ConnectedAccountsService.PENDING_COOKIE, "")
                .httpOnly(true).secure(true).sameSite("Lax").path("/").maxAge(0).build().toString());

        OAuth2AuthorizedClient client = authorizedClientService.loadAuthorizedClient(GOOGLE_CONNECT, oauthToken.getName());
        try {
            if (memberKey == null || client == null) {
                log.warn("[GoogleConnect] 연결 요청 정보 없음(만료 또는 직접 접근) memberKey={}, client={}", memberKey, client != null);
                response.sendRedirect(frontendUrl + "?error=connect_failed");
                return;
            }

            OAuth2AccessToken accessToken = client.getAccessToken();
            String refreshToken = client.getRefreshToken() != null ? client.getRefreshToken().getTokenValue() : null;
            LocalDateTime expiry = accessToken.getExpiresAt() != null
                    ? LocalDateTime.ofInstant(accessToken.getExpiresAt(), ZoneId.systemDefault())
                    : LocalDateTime.now().plusHours(1);
            String email = (String) oauthToken.getPrincipal().getAttributes().get("email");

            connectedAccountsService.saveOrUpdate(memberKey, "google", email, accessToken.getTokenValue(), refreshToken, expiry);
            log.info("[GoogleConnect] Google 계정 연결 완료 memberKey={}", memberKey); // 토큰은 로그에 남기지 않음
            response.sendRedirect(frontendUrl + "?connected=google");
        } finally {
            // 토큰은 DB에 저장했으니 메모리에 남은 인가 정보는 지운다
            if (client != null) authorizedClientService.removeAuthorizedClient(GOOGLE_CONNECT, oauthToken.getName());
        }
    }

    private static String readCookie(HttpServletRequest request, String name) {
        if (request.getCookies() == null) return null;
        for (Cookie cookie : request.getCookies()) {
            if (name.equals(cookie.getName())) return cookie.getValue();
        }
        return null;
    }

    private static @NonNull SocialUserInfo getSocialUserInfo(OAuth2AuthenticationToken oauthToken) {
        String registrationId = oauthToken.getAuthorizedClientRegistrationId();
        OAuth2User oauth2User = oauthToken.getPrincipal();
        assert oauth2User != null;
        Map<String, Object> attributes = oauth2User.getAttributes();

        return switch (registrationId.toLowerCase()) {
            case "google" -> new GoogleUserInfo(attributes);
            case "kakao" -> new KakaoUserInfo(attributes);
            case "naver" -> new NaverUserInfo(attributes);
            case "github" -> new GithubUserInfo(attributes);
            default -> throw new IllegalArgumentException("Unsupported provider: " + registrationId);
        };
    }
}
