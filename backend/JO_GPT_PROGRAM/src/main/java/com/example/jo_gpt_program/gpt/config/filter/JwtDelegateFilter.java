package com.example.jo_gpt_program.gpt.config.filter;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;

@Slf4j
@Component
public class JwtDelegateFilter extends OncePerRequestFilter {

    private final ObjectMapper objectMapper = new ObjectMapper();
    @Value("${spring.memberSecurity.url}")
    private String memberSecurityUrl;

    // ✅ /connect/** 경로는 토큰 검증 건너뜀
    //    ([초기 버전] Google 계정 연결(Connect) API용. 현재 컨트롤러는 제거됨)
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.startsWith("/connect/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String token = null;
        if (request.getCookies() != null) {
            for (Cookie cookie : request.getCookies()) {
                if ("ACCESS_TOKEN".equals(cookie.getName())) {
                    token = cookie.getValue() == null ? null : cookie.getValue().trim();
                    break;
                }
            }
        }

        // access가 없으면 MembersSecurity를 호출하지 않음 (요청마다 원격 호출되는 증폭 방지)
        // refresh는 넘기지 않는다: 갱신은 프론트가 401을 받고 /refreshToken/login/refresh로 직접 한다.
        // 여기서 갱신하면 새 쿠키가 이 요청의 응답(LLM 호출로 수십 초)에 실려 늦게 도착해 세션이 폐기됐다.
        if (token == null || token.isEmpty()) {
            filterChain.doFilter(request, response);
            return;
        }

        try {
            String validateUrl = memberSecurityUrl + "/auth/validate";
            log.debug("[JwtDelegateFilter] 검증 요청 URL={}", validateUrl);

            URL url = new URL(validateUrl);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(3000);
            int statusCode = conn.getResponseCode();
            log.debug("[JwtDelegateFilter] 응답 코드={}", statusCode);

            if (statusCode == 200) {
                String body;
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    body = br.lines().collect(Collectors.joining());
                }
                log.debug("[JwtDelegateFilter] 응답 body 길이={}", body.length()); // 회원 정보라 본문은 남기지 않음

                UserInfoDto userInfo = objectMapper.readValue(body, UserInfoDto.class);
                SecurityContextHolder.getContext().setAuthentication(
                        new UsernamePasswordAuthenticationToken(userInfo, null, userInfo.getAuthorities()));

            } else {
                log.warn("[JwtDelegateFilter] 토큰 검증 실패 statusCode={}", statusCode);
                SecurityContextHolder.clearContext();
            }

            conn.disconnect();

        } catch (Exception e) {
            log.error("[JwtDelegateFilter] 검증 중 에러: {}", e.getMessage());
            SecurityContextHolder.clearContext();
        }

        filterChain.doFilter(request, response);
    }
}
