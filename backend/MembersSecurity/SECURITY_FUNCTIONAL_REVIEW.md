# MembersSecurity 모듈 보안·기능 검토

검토 기준일: 2026-10-30  
검토 범위: `backend/MembersSecurity/src/main/java` 정적 코드 및 컴파일 검토  
상태: 코드 수정·DB 변경은 수행하지 않음 (`:MembersSecurity:compileJava` 통과 확인)

---

## 1. 보안 문제

### 1.1 [Medium] Electron OAuth2 로그인 시 토큰을 커스텀 URL 파라미터로 노출

- 위치: `src/main/java/com/example/memberssecurity/security/config/handler/OAuth2LoginSuccessHandler.java:84-91`
- `client=electron`인 경우 `jo-gpt://auth?token={accessToken}&refreshtoken={refreshToken}`으로 리다이렉트하여, 브라우저 히스토리와 OS 커스텀 URI 호출 로그에 액세스·리프레시 토큰이 그대로 남음
- 일반 웹 사용자가 `?client=electron`이 포함된 OAuth 로그인 링크를 클릭할 경우 커스텀 스킴을 통해 토큰이 외부 앱으로 전달될 위험이 있음

개선:

- Redis에 짧은 유효시간(예: 30초)을 가진 일회용 인가 코드(`code`)를 저장한 뒤 `jo-gpt://auth?code={code}`로 전달하고, Electron 앱이 백엔드 API(`POST`)로 코드를 보내 토큰과 교환하도록 변경

### 1.2 [Medium] ID 단독 기준 로그인 실패 잠금으로 인한 계정 잠금(DoS)

- 위치: `src/main/java/com/example/memberssecurity/member/service/LoginAttemptService.java:27-40`
- 요청 IP 구분 없이 `memberId`만으로 15분 내 5회 실패 시 계정을 15분간 차단(HTTP 429)함
- 공격자가 특정 사용자의 ID를 알고 있으면 15분마다 5회 실패 요청을 보내 해당 사용자의 정상 로그인을 지속적으로 막을 수 있음

개선:

- 실패 횟수 카운트 키를 `memberId + clientIp` 조합으로 분리하거나, CAPTCHA 및 점진적 지연(Backoff) 적용

### 1.3 [Low/Medium] GET 방식 로그아웃 허용으로 인한 강제 로그아웃

- 위치: `src/main/java/com/example/memberssecurity/member/restController/MemberController.java:115-129`
- `@GetMapping("/logout")`이 정의되어 있고 쿠키가 `SameSite=Lax`이므로, 외부 사이트의 링크 클릭이나 이미지/이동 요청만으로도 사용자의 의도와 무관하게 로그아웃될 수 있음

개선:

- 로그아웃은 `POST`만 허용하고 `GET /login/logout` 메서드는 제거

---

## 2. 기능 및 설계 문제

### 2.1 [중간] `MemberService`의 `UserDetailsService` 중복 구현 및 `null` 반환

- 위치:
  - `src/main/java/com/example/memberssecurity/member/service/MemberService.java:29, 97-100`
  - `src/main/java/com/example/memberssecurity/member/service/CustomUserDetailsService.java:19-33`
- `CustomUserDetailsService`가 이미 `UserDetailsService`를 구현하고 있는데, `MemberService`도 `implements UserDetailsService`를 선언하고 `loadUserByUsername()`에서 `return null;`을 반환함
- Spring Security에서 `loadUserByUsername()`의 `null` 반환은 인터페이스 계약 위반이며, 빈 주입 시 충돌 원인이 됨

개선:

- `MemberService`에서 `implements UserDetailsService` 및 `loadUserByUsername()` 삭제

### 2.2 [낮음] OAuth2 로그인 성공 시 `needsNickname` 쿼리 파라미터 중복

- 위치: `src/main/java/com/example/memberssecurity/security/config/handler/OAuth2LoginSuccessHandler.java:101-103`
- `needsNickname`이 `true`일 때 101행에서 `?needsNickname=true`를 붙인 뒤 102~103행에서 다시 `&needsNickname=true`를 이어붙여 `?needsNickname=true&needsNickname=true`가 됨

### 2.3 [낮음] `STATELESS` 정책과 `HttpSession` 사용 혼재 및 이중 로그인 필터

- 위치:
  - `src/main/java/com/example/memberssecurity/security/config/filter/ClientTypeFilter.java:25`
  - `src/main/java/com/example/memberssecurity/security/config/filter/LoginFilter.java:33`
  - `src/main/java/com/example/memberssecurity/security/config/security/SecurityConfig.java:107`
- `SessionCreationPolicy.STATELESS` 설정 상태에서 `ClientTypeFilter`가 `request.getSession().setAttribute("client", "electron")`을 사용함 (쿠키 또는 OAuth2 state/AuthorizationRequest 속성으로 일원화 권장)
- `LoginFilter`(`POST /api/auth/login`)와 `MemberController`(`POST /login/auth/login`) 두 가지 로그인 경로가 공존하며 `SecurityConfig`의 `permitAll()`에는 `/login/auth/login`만 명시되어 있음

---

## 3. 정상 확인 항목

- **Refresh Token 회전(RTR) 및 재사용 감지**: `RefreshTokenService`에서 Redis Lua 스크립트를 사용해 10초 유예기간(동시 요청 대응)과 직전 토큰 재사용 시 전체 세션 폐기를 원자적으로 처리함
- **OAuth2 인가 요청 보호**: `RedisOAuth2AuthorizationRequestRepository`에서 `getAndDelete`로 재전송 공격을 방지하고 안전한 Jackson 직렬화를 사용함
- **쿠키 보안 속성**: `TokenCookies`에서 `httpOnly(true)`, `secure(true)`, `sameSite("Lax")` 적용 확인
