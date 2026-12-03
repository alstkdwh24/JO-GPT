package com.example.memberssecurity.member.restController;

import com.example.memberssecurity.member.service.ConnectedAccountsService;
import com.example.memberssecurity.security.config.dto.CustomUserDetails;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;

// Google 계정 연결(Connect) — Gmail·Calendar 호출에 쓸 Google 토큰을 회원에 연결한다.
// 로그인한 회원만 쓸 수 있다(SecurityConfig에서 /connect/**는 인증 필요).
@RestController
@RequiredArgsConstructor
@RequestMapping("/connect")
public class ConnectedAccountsController {

    private final ConnectedAccountsService connectedAccountsService;

    // Google 계정 연결 시작 → google-connect OAuth2 로그인으로 넘긴다
    @GetMapping("/google")
    public void connectGoogle(@AuthenticationPrincipal CustomUserDetails user,
                              HttpServletResponse response) throws IOException {
        String pendingId = connectedAccountsService.startPending(user.getMemberId());

        // Google에서 돌아오는 요청(top-level GET)에도 실려 오도록 SameSite=Lax
        ResponseCookie cookie = ResponseCookie.from(ConnectedAccountsService.PENDING_COOKIE, pendingId)
                .httpOnly(true)
                .secure(true)
                .sameSite("Lax")
                .path("/")
                .maxAge(ConnectedAccountsService.PENDING_TTL)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());

        response.sendRedirect("/oauth2/authorization/google-connect");
    }

    @GetMapping("/list")
    public ResponseEntity<?> getConnectedAccounts(@AuthenticationPrincipal CustomUserDetails user) {
        return ResponseEntity.ok(connectedAccountsService.getList(user.getMemberId()));
    }

    @DeleteMapping("/{accountKey}")
    public ResponseEntity<Void> disconnect(@AuthenticationPrincipal CustomUserDetails user,
                                           @PathVariable Long accountKey) {
        boolean removed = connectedAccountsService.disconnect(user.getMemberId(), accountKey);
        return removed ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }
}
