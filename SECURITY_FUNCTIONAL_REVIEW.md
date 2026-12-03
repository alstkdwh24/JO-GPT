# AI_Universal_Controller (JO-GPT) 보안·기능 검토

검토 기준일: 2026-10-30  
검토 범위: `backend/EntityCom`, `backend/MembersSecurity`, `backend/JO_GPT_PROGRAM` 정적 코드 및 컴파일 검토  
상태: 코드 수정·DB 변경·외부 API 실제 호출은 수행하지 않음 (`gradlew.bat compileJava` 통과 확인)

---

## 1. 최우선 보안 문제

### 1.1 [Critical] YouTube 요약 기능의 파이썬 명령 주입 (RCE) 및 프로세스 타임아웃 부재

- 위치: `backend/JO_GPT_PROGRAM/src/main/java/com/example/jo_gpt_program/gpt/service/YouTubeSummaryService.java:17-44`
- `extractVideoId()`에서 URL 분리 시 `videoId` 형식 검증(길이·정규식)이 없음
- `getTranscript()`에서 `ProcessBuilder("python3", "-c", ...)`의 파이썬 인라인 코드 문자열에 `videoId`를 문자열 결합(`+`)으로 직접 삽입함
- 악성 URL(예: `https://www.youtube.com/watch?v=';__import__('os').system('...');#`)이 입력되면 서버 권한으로 임의 파이썬 코드가 실행됨
- `p.waitFor()`에 타임아웃이 없어 프로세스가 멈추면 요청 스레드가 무한 대기함

개선:

```java
private static final java.util.regex.Pattern VIDEO_ID_PATTERN =
        java.util.regex.Pattern.compile("^[a-zA-Z0-9_-]{11}$");

private String extractVideoId(String url) {
    String id = null;
    if (url.contains("v=")) {
        id = url.split("v=")[1].split("&")[0];
    } else if (url.contains("youtu.be/")) {
        id = url.split("youtu.be/")[1].split("\\?")[0];
    }
    if (id == null || !VIDEO_ID_PATTERN.matcher(id).matches()) {
        throw new IllegalArgumentException("유효하지 않은 YouTube 영상 ID입니다.");
    }
    return id;
}

public String getTranscript(String videoId) throws Exception {
    String pyScript = "import sys; from youtube_transcript_api import YouTubeTranscriptApi; " +
            "t=YouTubeTranscriptApi().fetch(sys.argv[1], languages=['ko','en']); " +
            "print(' '.join([s.text for s in t]))";
    ProcessBuilder pb = new ProcessBuilder("python3", "-c", pyScript, videoId);
    pb.redirectErrorStream(true);
    Process p = pb.start();
    if (!p.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)) {
        p.destroyForcibly();
        throw new java.util.concurrent.TimeoutException("자막 추출 시간 초과");
    }
    String result = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    if (p.exitValue() != 0) {
        throw new Exception("자막을 가져올 수 없는 영상입니다: " + result);
    }
    return result;
}
```

### 1.2 [High] LLM 프롬프트 주입 기반 무승인 메일 발송 및 CRLF 헤더 인젝션

- 위치:
  - `backend/JO_GPT_PROGRAM/src/main/java/com/example/jo_gpt_program/gpt/service/GoogleService.java:103-144`
  - `backend/JO_GPT_PROGRAM/src/main/java/com/example/jo_gpt_program/gpt/service/GmailService.java:57-68`
- 사용자 최종 승인(Confirmation) 없이 LLM 의도 분류(`MAIL_SEND`)와 파라미터 추출 결과만으로 즉시 메일을 발송함
- `GmailService.sendEmail()`에서 `"To: " + to + "\r\nSubject: " + subject ...`처럼 개행문자 검증 없이 원시 문자열을 조립해 `\r\nBcc:` 등 메일 헤더 주입이 가능함

개선:

- `sendEmailWithAttachment()`와 동일하게 `MimeMessage`를 사용하여 헤더를 안전하게 인코딩하고 `to`, `subject`의 `\r`, `\n` 포함 여부를 검증
- 메일 발송·캘린더 등록 등 외부 상태 변경 작업은 초안(Draft)을 먼저 보여주고 사용자 확인 요청 시에만 실행하도록 변경

### 1.3 [High] 암호화 키(`CHAT_ENCRYPT_KEY_V2`) 미설정 시 하드코딩된 기본 키·고정 IV로 폴백

- 위치: `backend/EntityCom/src/main/java/com/example/entitycom/converter/AesEncryptConverter.java:37-70`
- `CHAT_ENCRYPT_KEY_V2` 환경변수가 없을 때 경고만 남기고 코드에 공개된 기본 키(`JoGptDefaultKey1234567890123456`)와 고정 IV(`JoGptDefaultIV12`)를 사용하는 레거시 AES-CBC 모드로 신규 데이터를 암호화함
- 운영 배포 시 환경변수가 누락되면 Google OAuth 토큰과 대화 내역이 공개 키로 저장됨

개선:

- `CHAT_ENCRYPT_KEY_V2`가 설정되지 않았거나 32바이트가 아니면 신규 암호화 시 `IllegalStateException`을 발생시켜 안전하지 않은 저장을 차단(Fail-Fast)

### 1.4 [Medium] Electron OAuth2 로그인 시 토큰 URL 쿼리 파라미터 노출

- 위치: `backend/MembersSecurity/src/main/java/com/example/memberssecurity/security/config/handler/OAuth2LoginSuccessHandler.java:84-91`
- `client=electron`일 때 `jo-gpt://auth?token={accessToken}&refreshtoken={refreshToken}`으로 리다이렉트하여 브라우저 기록·OS URI 로그에 토큰이 노출됨

개선:

- Redis에 짧은 TTL(예: 30초)의 일회용 인가 코드(`code`)만 발급해 전달하고, Electron 앱이 백엔드 API로 코드를 교환해 토큰을 수령하도록 변경

### 1.5 [Medium] 외부 Google Access Token의 Redis 평문 저장

- 위치: `backend/JO_GPT_PROGRAM/src/main/java/com/example/jo_gpt_program/gpt/service/GoogleApiService.java:47, 66, 118-122`
- DB에는 `AesEncryptConverter`로 암호화해 저장하지만, Redis(`google:token:{memberKey}`)에는 55분간 평문으로 저장함

개선:

- Redis 캐시 저장 시에도 암호화를 적용하거나 접근 제어를 강화

### 1.6 [Medium] ID 단독 기준 로그인 실패 잠금으로 인한 계정 잠금(DoS) 및 GET 로그아웃 허용

- 위치:
  - `backend/MembersSecurity/src/main/java/com/example/memberssecurity/member/service/LoginAttemptService.java:27-40`
  - `backend/MembersSecurity/src/main/java/com/example/memberssecurity/member/restController/MemberController.java:115-129`
- IP 구분 없이 `memberId`만으로 15분 내 5회 실패 시 15분간 계정을 차단(429)하여, 제3자가 특정 회원의 ID로 고의 잠금을 유발할 수 있음
- `@GetMapping("/logout")`이 열려 있고 쿠키가 `SameSite=Lax`이므로 외부 링크 이동만으로 강제 로그아웃될 수 있음

개선:

- 로그인 실패 제한 키에 요청 IP를 조합하거나 점진적 지연·CAPTCHA 적용
- 로그아웃은 `POST`만 허용하고 `GET /login/logout` 엔드포인트 제거

---

## 2. 기능적으로 고쳐야 할 부분

### 2.1 [높음] RAG 벡터 저장 시 `memberKey` 메타데이터 누락 → 검색 항상 0건

- 위치: `backend/JO_GPT_PROGRAM/src/main/java/com/example/jo_gpt_program/gpt/service/RagService.java:45-63, 86-88`
- `saveDocument()`에서 `metadata`에 `memberKey`를 넣지 않는데, `findDocument()`에서는 `memberFilter(memberKey)`(`memberKey == ?`)로 필터링함
- 결과적으로 저장된 모든 문서가 필터와 매칭되지 않아 RAG 검색 결과가 항상 0건으로 반환됨
- 또한 58행과 62행에서 `documentCount`가 두 번 증가(`++documentCount`, `documentCount++`)되어 저장 개수가 2배로 집계됨

개선:

```java
metadata.put("memberKey", String.valueOf(memberKey));
```

### 2.2 [높음] 학술 검색 시 AI 응답을 `UserMessage`로 저장하고 사용자 질문은 누락

- 위치: `backend/JO_GPT_PROGRAM/src/main/java/com/example/jo_gpt_program/gpt/service/ScholarSearchService.java:156-157, 214-215`
- AI 응답(`response`)을 `UserMessage`로 대화 메모리에 저장하고 정작 사용자의 질문(`dto.getMyChatContents()`)은 저장하지 않아 이후 대화 맥락이 왜곡됨

개선:

```java
String conversationId = dto.getShowChatKey().toString();
chatMemory.add(conversationId, new UserMessage(dto.getMyChatContents()));
chatMemory.add(conversationId, new AssistantMessage(response));
```

### 2.3 [높음] 빈 메일함·빈 캘린더·종일 일정 조회 시 `NullPointerException`

- 위치:
  - `backend/JO_GPT_PROGRAM/src/main/java/com/example/jo_gpt_program/gpt/service/GmailService.java:36-39`
  - `backend/JO_GPT_PROGRAM/src/main/java/com/example/jo_gpt_program/gpt/service/CalendarService.java:30-36`
- Google API는 메일이나 일정이 0건일 때 빈 리스트 대신 `null`을 반환하므로 `.getMessages().stream()`, `.getItems().stream()` 호출 시 즉시 500 NPE가 발생함
- 캘린더 종일 일정은 `e.getStart().getDateTime()`이 `null`이고 `getDate()`에만 값이 들어 있어 null 체크가 필요함

### 2.4 [중간] `MemberService`의 `UserDetailsService` 중복 구현 및 `null` 반환

- 위치: `backend/MembersSecurity/src/main/java/com/example/memberssecurity/member/service/MemberService.java:29, 97-100`
- `CustomUserDetailsService`가 이미 존재하는데 `MemberService`도 `UserDetailsService`를 구현하고 `loadUserByUsername()`에서 `return null;`을 반환함 (Spring Security 계약 위반)

개선:

- `MemberService`에서 `implements UserDetailsService`와 `loadUserByUsername()` 제거

### 2.5 [중간/낮음] 외부 호출·필터·핸들러 세부 결함

- `OAuth2LoginSuccessHandler.java:101-103`: `needsNickname=true`일 때 `?needsNickname=true&needsNickname=true`로 쿼리 파라미터가 중복 생성됨
- `JwtDelegateFilter.java:43-76`: 매 요청마다 `MembersSecurity`의 `/auth/validate`를 동기 HTTP로 호출해 지연·장애 전파 위험이 있으며, 쿠키만 전달하고 `Authorization: Bearer` 헤더는 처리하지 않음
- `GoogleApiService.java:30, 73, 105`: `new RestTemplate()` 타임아웃 미설정, `private` 메서드의 `@Transactional` 미적용(self-invocation), `(Integer) body.get("expires_in")` 형변환 주의
- `KakaoMapService.java:45-50`: `restTemplate.exchange()`가 `try-catch` 밖에 위치해 외부 장애 시 예외가 그대로 전파됨
- `ScholarSearchService.java:222`: 주입받은 `restTemplate` 대신 매번 `new RestTemplate()` 생성

---

## 3. 정상 동작·안전 확인 항목

- **채팅방 소유권(IDOR) 방어**: `ShowChatService.checkOwner()` 및 `findOwnedShowChat()`으로 타인 채팅방 접근·삭제·작성 시 403 차단
- **Refresh Token 회전(RTR) 및 탈취 감지**: `RefreshTokenService`에서 Redis Lua 스크립트로 10초 유예기간 및 직전 토큰 재사용 시 전체 세션 폐기 구현
- **토큰 쿠키 보안 속성**: `TokenCookies`에 `HttpOnly`, `Secure`, `SameSite=Lax` 설정
- **OAuth2 인가 요청 보호**: `RedisOAuth2AuthorizationRequestRepository`에서 `getAndDelete`로 1회 소비 및 안전한 Jackson 직렬화 사용

---

## 4. 추천 수정 순서

1. `YouTubeSummaryService` 파이썬 명령 주입(RCE) 차단 및 프로세스 타임아웃 추가
2. `RagService` 메타데이터 `memberKey` 추가 및 `documentCount` 이중 증가 수정
3. `GmailService` / `CalendarService` null 체크 추가 및 `MimeMessage` 기반 메일 전송으로 변경
4. `ScholarSearchService` 대화 메모리(`UserMessage` / `AssistantMessage`) 저장 오류 수정
5. `MemberService`의 불필요한 `UserDetailsService` 구현 제거
6. `AesEncryptConverter` V2 키 미설정 시 Fail-Fast 적용
7. `OAuth2LoginSuccessHandler` 쿼리 중복 수정 및 Electron 일회용 코드 교환 방식 도입

---

## 5. 검토 한계

- `gradlew.bat compileJava` 컴파일 성공은 확인했으나, 실제 서버 기동 및 외부 연동(Google, Kakao, Tavily, Chroma, Supabase) 통합 테스트는 수행하지 않음
- `.env`, `*.properties`, `*.yml` 등 비밀 설정 파일은 열지 않음
