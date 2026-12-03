# JO_GPT_PROGRAM 모듈 보안·기능 검토

검토 기준일: 2026-10-30  
검토 범위: `backend/JO_GPT_PROGRAM/src/main/java` 정적 코드 및 컴파일 검토  
상태: 코드 수정·DB 변경·외부 API 호출은 수행하지 않음 (`:JO_GPT_PROGRAM:compileJava` 통과 확인)

---

## 1. 최우선 보안 문제

### 1.1 [Critical] `YouTubeSummaryService` 파이썬 명령 주입 (RCE) 및 타임아웃 부재

- 위치: `src/main/java/com/example/jo_gpt_program/gpt/service/YouTubeSummaryService.java:17-44`
- `extractVideoId()`에서 URL의 `v=` 또는 `youtu.be/` 뒤 문자열을 정규식 검증 없이 추출한 뒤, `getTranscript()`의 `python3 -c` 인라인 스크립트 문자열에 직접 이어 붙임(`"t=YouTubeTranscriptApi().fetch('" + videoId + "',...)"`)
- 악의적인 URL이 포함된 채팅 메시지가 입력되면 서버 권한으로 임의의 파이썬 명령이 실행됨
- `p.waitFor()`에 타임아웃이 없어 파이썬 프로세스가 멈추면 스레드가 영구 대기함

개선:

- `videoId`를 `^[a-zA-Z0-9_-]{11}$` 정규식으로 검증
- 파이썬 코드 문자열 결합 대신 `sys.argv[1]` 인자로 전달하고 `p.waitFor(30, TimeUnit.SECONDS)` 적용

### 1.2 [High] LLM 프롬프트 주입 기반 무승인 메일 발송 및 CRLF 헤더 인젝션

- 위치:
  - `src/main/java/com/example/jo_gpt_program/gpt/service/GoogleService.java:103-144`
  - `src/main/java/com/example/jo_gpt_program/gpt/service/GmailService.java:57-68`
- 사용자 최종 확인 없이 LLM의 의도 분류(`MAIL_SEND`)만으로 즉시 메일이 발송되어, 외부 문서·검색 결과를 통한 간접 프롬프트 주입에 취약함
- `GmailService.sendEmail()`에서 `"To: " + to + "\r\nSubject: " + subject ...`처럼 개행문자 검증 없이 원시 문자열로 헤더를 조립하여 `\r\nBcc:` 등 헤더 인젝션이 가능함

개선:

- `sendEmail()`에서도 `MimeMessage`를 사용하여 헤더를 안전하게 생성하고 개행문자(`\r`, `\n`) 검증 추가
- 메일 발송·일정 등록 전 사용자에게 발송 내용을 보여주고 승인을 받는 2단계 확인 흐름 도입

### 1.3 [Medium] 외부 Google Access Token의 Redis 평문 저장

- 위치: `src/main/java/com/example/jo_gpt_program/gpt/service/GoogleApiService.java:47, 66, 118-122`
- DB에는 암호화해 저장하지만 Redis 캐시(`google:token:{memberKey}`)에는 55분간 평문으로 저장함

---

## 2. 기능적으로 고쳐야 할 부분

### 2.1 [높음] RAG 벡터 저장 시 `memberKey` 메타데이터 누락 → 검색 항상 0건

- 위치: `src/main/java/com/example/jo_gpt_program/gpt/service/RagService.java:45-63, 86-88`
- `saveDocument()`에서 `metadata` 맵에 `memberKey`를 저장하지 않는데, `findDocument()`에서는 `memberFilter(memberKey)`(`memberKey == ?`)로 필터링함
- 저장된 문서 중 필터 조건을 만족하는 문서가 없어 모든 RAG 검색 결과가 0건이 됨
- 58행과 62행에서 `documentCount`가 두 번 증가(`++documentCount`, `documentCount++`)되어 반환 개수가 실제의 2배로 계산됨

개선:

- `metadata.put("memberKey", String.valueOf(memberKey));` 추가 및 `documentCount` 중복 증가 제거

### 2.2 [높음] 학술 검색 시 AI 응답을 `UserMessage`로 저장하고 사용자 질문은 누락

- 위치: `src/main/java/com/example/jo_gpt_program/gpt/service/ScholarSearchService.java:156-157, 214-215`
- 학술 검색 결과를 `chatMemory`에 넣을 때 AI 응답(`response`)을 `UserMessage`로 잘못 저장하고, 사용자 질문(`dto.getMyChatContents()`)은 저장하지 않아 이후 대화 맥락이 깨짐

개선:

- 사용자 질문은 `UserMessage`로, AI 응답은 `AssistantMessage`로 구분하여 저장

### 2.3 [높음] 빈 메일함·빈 캘린더·종일 일정 조회 시 `NullPointerException`

- 위치:
  - `src/main/java/com/example/jo_gpt_program/gpt/service/GmailService.java:36-39`
  - `src/main/java/com/example/jo_gpt_program/gpt/service/CalendarService.java:30-36`
- Google Gmail/Calendar API는 조회 결과가 없을 때 빈 리스트가 아니라 `null`을 반환하므로 `.getMessages().stream()`, `.getItems().stream()`에서 즉시 NPE가 발생함
- 종일 일정은 `e.getStart().getDateTime()`이 `null`이고 `getDate()`에만 값이 있으므로 null 분기 처리가 필요함

### 2.4 [중간/낮음] 인증 위임 필터 및 외부 API 호출 안정성

- `JwtDelegateFilter.java:43-76`: 모든 요청마다 `MembersSecurity` 서버의 `/auth/validate`로 동기 HTTP 요청을 보내 지연과 장애 전파 위험이 있으며, 쿠키만 읽고 `Authorization: Bearer` 헤더는 전달하지 않음
- `GoogleApiService.java:30, 73, 105`: `new RestTemplate()` 타임아웃 미설정, `private` 메서드의 `@Transactional` 미동작, `expires_in` 형변환 주의
- `KakaoMapService.java:45-50`: `restTemplate.exchange()`가 `try-catch` 밖에 있어 외부 장애 시 예외가 그대로 전파됨
- `ScholarSearchService.java:222`: 주입된 `restTemplate` 대신 매 요청마다 `new RestTemplate()`을 생성함
- `AlertService.java:31-32`, `AlertController.java:34`: `SseEmitter`의 `onError` 정리 핸들러 보완 및 `auth.getPrincipal()` 캐스팅 가드 필요

---

## 3. 정상 확인 항목

- **채팅방 소유권(IDOR) 방어**: `ShowChatService.checkOwner()` 및 `findOwnedShowChat()`을 통해 타인의 채팅방 조회·삭제·메시지 추가 시 403 Forbidden 처리 확인
