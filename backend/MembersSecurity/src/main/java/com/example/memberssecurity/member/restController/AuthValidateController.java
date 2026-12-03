package com.example.memberssecurity.member.restController;

import com.example.memberssecurity.member.dto.UserInfoDto;
import com.example.memberssecurity.security.config.jwt.JWTUtils;
import com.example.memberssecurity.security.config.jwt.TokenCookies;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// 다른 백엔드 서비스(JO_GPT 등)의 JwtDelegateFilter가 요청마다 호출하는 토큰 검증 API
@Slf4j
@RestController
@RequestMapping("/auth")
public class AuthValidateController {

    private final JWTUtils jwtUtils;

    public AuthValidateController(JWTUtils jwtUtils) {
        this.jwtUtils = jwtUtils;
    }

    @GetMapping("/validate")
    public ResponseEntity<UserInfoDto> validate(HttpServletRequest request) {
        String accessToken = TokenCookies.resolveAccessToken(request);

        // 만료·없음이면 401만 돌려주고 여기서 refresh를 회전하지 않는다.
        // 여기서 회전하면 새 쿠키가 호출한 서비스의 응답(LLM처럼 수십 초 걸림)에 실려 늦게 도착하고,
        // 그 사이 브라우저가 옛 refresh를 보내 재사용 감지로 세션이 폐기됐다.
        // 회전은 /refreshToken/login/refresh 한 곳에서만 한다.
        if (accessToken == null || "null".equals(accessToken)) {
            return ResponseEntity.status(401).build();
        }
        try {
            Claims claims = jwtUtils.parse(accessToken, JWTUtils.TYPE_ACCESS);
            if (jwtUtils.isBlacklisted(claims)) {
                return ResponseEntity.status(401).build();
            }
            return ResponseEntity.ok(buildUserInfoDto(claims));
        } catch (JwtException | IllegalArgumentException e) {
            return ResponseEntity.status(401).build();
        }
    }

    private UserInfoDto buildUserInfoDto(Claims claims) {
        return UserInfoDto.builder()
                .memberId(String.valueOf(JWTUtils.memberKey(claims)))
                .role(JWTUtils.role(claims))
                .build();
    }
}
