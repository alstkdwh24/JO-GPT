package com.example.memberssecurity.security.config.filter;

import com.example.memberssecurity.member.service.ElectronLoginCodeService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

// OAuth2 로그인 시작 전에 client=electron 파라미터를 세션에 저장하는 필터
// OAuth2 인증 중간에 파라미터가 사라지기 때문에 세션에 미리 저장해둠
public class ClientTypeFilter extends OncePerRequestFilter {

    public static final String ATTR_CLIENT = "client";
    public static final String ATTR_CODE_CHALLENGE = "electron_code_challenge";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        // /oauth2/authorization/** 요청일 때만 처리
        String uri = request.getRequestURI();
        if (uri.startsWith("/oauth2/authorization/")) {
            String client = request.getParameter("client");
            if ("electron".equals(client)) {
                // Electron은 PKCE 필수: 로그인 후 주소에는 일회용 코드만 싣고, 토큰 교환 때 verifier로 본인 확인
                String challenge = request.getParameter("code_challenge");
                if (!"S256".equals(request.getParameter("code_challenge_method"))
                        || !ElectronLoginCodeService.isValidChallenge(challenge)) {
                    response.sendError(HttpServletResponse.SC_BAD_REQUEST, "code_challenge(S256)가 필요합니다.");
                    return;
                }
                // 세션에 저장 (OAuth2LoginSuccessHandler에서 꺼내서 사용)
                request.getSession().setAttribute(ATTR_CLIENT, "electron");
                request.getSession().setAttribute(ATTR_CODE_CHALLENGE, challenge);
            } else if (request.getSession(false) != null) {
                // 같은 브라우저에서 Electron 로그인을 시작했다가 웹 로그인을 하면 웹 로그인이 jo-gpt://로 가던 것 방지
                request.getSession(false).removeAttribute(ATTR_CLIENT);
                request.getSession(false).removeAttribute(ATTR_CODE_CHALLENGE);
            }
        }
        filterChain.doFilter(request, response);
    }
}
