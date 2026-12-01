package com.example.memberssecurity.member.restController;

import com.example.entitycom.entity.member.Members;
import com.example.memberssecurity.member.dto.request.LoginDto;
import com.example.memberssecurity.member.dto.request.SignUpDto;
import com.example.memberssecurity.member.dto.response.MemberDto;
import com.example.memberssecurity.member.service.ElectronLoginCodeService;
import com.example.memberssecurity.member.service.LoginAttemptService;
import com.example.memberssecurity.member.service.MemberService;
import com.example.memberssecurity.member.service.RefreshTokenService;
import com.example.memberssecurity.security.config.dto.CustomUserDetails;
import com.example.memberssecurity.security.config.jwt.JWTUtils;
import com.example.memberssecurity.security.config.jwt.TokenCookies;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.Map;

@RestController
@RequestMapping("/login")
@Slf4j
public class MemberController {
private final String memberSecurityUrl;
    private final MemberService memberService;
    private final JWTUtils jWTUtils;
    private final RefreshTokenService refreshTokenService;
    private final TokenCookies tokenCookies;
    private final LoginAttemptService loginAttemptService;
    private final ElectronLoginCodeService electronLoginCodeService;

    public MemberController(@Value("${MEMBER_SECURITY_URL}") String memberSecurityUrl, MemberService memberService, JWTUtils jWTUtils, RefreshTokenService refreshTokenService, TokenCookies tokenCookies, LoginAttemptService loginAttemptService, ElectronLoginCodeService electronLoginCodeService) {
        this.loginAttemptService = loginAttemptService;
        this.memberSecurityUrl = memberSecurityUrl;
        this.memberService = memberService;
        this.jWTUtils = jWTUtils;
        this.refreshTokenService = refreshTokenService;
        this.tokenCookies = tokenCookies;
        this.electronLoginCodeService = electronLoginCodeService;
    }

    @PostMapping("/auth/login")
    public ResponseEntity<MemberDto> login(@RequestBody  LoginDto dto, HttpServletResponse response){

        // 무차별 대입 방지: 15분 안에 5번 실패한 아이디는 차단 (429)
        if (loginAttemptService.isBlocked(dto.getMemberId())) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header("Retry-After", String.valueOf(LoginAttemptService.WINDOW.toSeconds())).build();
        }
        Members member;
        try {
            member = memberService.login(dto);
        } catch (RuntimeException e) {
            loginAttemptService.onFailure(dto.getMemberId());
            throw e;
        }
        loginAttemptService.onSuccess(dto.getMemberId());
        // access 30분 + refresh 14일(Redis 저장·회전)
        tokenCookies.write(response, refreshTokenService.issue(member.getMemberKey(), member.getRole()));

        return ResponseEntity.ok(MemberDto.builder()
                .memberId(member.getMemberId())
                .nickname(member.getNickname())
                .role(member.getRole())
                .build());    }

    // Electron 소셜 로그인: 딥링크로 받은 일회용 코드 + PKCE code_verifier → 토큰
    // Electron 메인 프로세스가 호출하므로 쿠키 대신 본문으로 돌려줌 (주소·브라우저 기록에 토큰이 남지 않게)
    @PostMapping("/electron/exchange")
    public ResponseEntity<Map<String, String>> exchangeElectronCode(@RequestBody Map<String, String> body) {
        return electronLoginCodeService.exchange(body.get("code"), body.get("codeVerifier"))
                .map(tokens -> ResponseEntity.ok()
                        .header(HttpHeaders.CACHE_CONTROL, "no-store")
                        .body(Map.of("accessToken", tokens.accessToken(), "refreshToken", tokens.refreshToken())))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", "invalid_grant")));
    }

    @PostMapping("/signUp")
    public ResponseEntity<String> signUp(@RequestBody SignUpDto dto) {
        try {
            memberService.signUp(dto);
            return ResponseEntity.ok("success");
        } catch (DataIntegrityViolationException e) {
            // 같은 아이디로 동시에 가입하면 exists 확인을 둘 다 통과함 → 유니크 제약 위반으로 커밋 실패.
            // DB 오류 문구(테이블·제약 이름)를 응답에 싣지 않도록 고정 문구로 응답
            log.info("회원가입 유니크 충돌(동시 가입 추정)");
            return ResponseEntity.status(HttpStatus.CONFLICT).body("이미 존재하는 아이디입니다.");
        } catch (RuntimeException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(e.getMessage());
        }
    }

    @GetMapping("/myInfo")
    public ResponseEntity<?> getMemberInfo() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        // 1. 인증 정보 및 익명 사용자 체크
        if (authentication == null || !authentication.isAuthenticated() ||
                "anonymousUser".equals(String.valueOf(authentication.getPrincipal()))) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("로그인이 필요합니다.");
        }
        // 사용자 정보를 가져오기 위한 객체 생성
        CustomUserDetails userDetails = (CustomUserDetails) authentication.getPrincipal();
        // 사용자 ID 추출
        Long memberId = userDetails.getMemberId();

        return memberService.memberUserInfo(memberId)
                .<ResponseEntity<?>>map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    @PutMapping("/nickname")
    public ResponseEntity<String> updateNickname(@RequestBody Map<String, String> body) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated() ||
                "anonymousUser".equals(String.valueOf(authentication.getPrincipal()))) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("로그인이 필요합니다.");
        }
        String nickname = body.get("nickname");
        if (nickname == null || nickname.trim().isEmpty()) {
            return ResponseEntity.badRequest().body("닉네임을 입력해주세요.");
        }
        CustomUserDetails userDetails = (CustomUserDetails) authentication.getPrincipal();
        memberService.updateNickname(userDetails.getMemberId(), nickname.trim());
        return ResponseEntity.ok("success");
    }

    @GetMapping("/logout")
    public void logout(HttpServletRequest request, HttpServletResponse response) throws IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        // access jti 블랙리스트 + Redis refresh 삭제
        refreshTokenService.revoke(TokenCookies.resolveAccessToken(request), TokenCookies.read(request, TokenCookies.REFRESH));
        tokenCookies.clear(response);

        if (authentication != null) {
            new SecurityContextLogoutHandler().logout(request, response, authentication);
        }

        // @RestController에서는 "redirect:..." 문자열을 반환하면 리다이렉트되지 않음
        // 직접 response를 사용하여 리다이렉트 시킴
        response.sendRedirect(memberSecurityUrl +"/home/GPT-Home");
    }

}
