# EntityCom 모듈 보안·기능 검토

검토 기준일: 2026-10-30  
검토 범위: `backend/EntityCom/src/main/java` 정적 코드 및 컴파일 검토  
상태: 코드 수정·DB 변경은 수행하지 않음 (`:EntityCom:compileJava` 통과 확인)

---

## 1. 보안 문제

### 1.1 [High] `AesEncryptConverter` 환경변수 미설정 시 하드코딩된 기본 키·고정 IV 폴백

- 위치: `src/main/java/com/example/entitycom/converter/AesEncryptConverter.java:37-70`
- `CHAT_ENCRYPT_KEY_V2` 환경변수가 설정되지 않았을 때 서버 기동을 중단하지 않고 경고 로그만 출력한 뒤, 소스코드에 하드코딩된 기본 키(`JoGptDefaultKey1234567890123456`)와 고정 IV(`JoGptDefaultIV12`)를 사용하는 레거시 AES-CBC(`encryptLegacy`) 방식으로 암호화를 수행함
- 이 컨버터는 `ConnectedAccounts`(Google OAuth `access_token`, `refresh_token`), `Members`(`nickname`), `GptChat`, `MyChat` 등 핵심 민감 컬럼에 사용되므로, 운영 환경에서 환경변수 설정이 누락되면 DB 유출 시 모든 토큰과 대화가 즉시 복호화될 위험이 있음

개선:

- 신규 암호화(`convertToDatabaseColumn`) 시 `CHAT_ENCRYPT_KEY_V2`(32바이트 Base64)가 없으면 `IllegalStateException`을 던져 잘못된 키로 저장되는 것을 차단(Fail-Fast)
- 소스코드 내 하드코딩된 기본 키·고정 IV 상수 제거 (기존 V1 데이터 복호화가 꼭 필요한 경우에만 별도 환경변수로 주입)

---

## 2. 정상 확인 항목

- AES-256-GCM(`v2:`) 전환 구조 자체는 매 암호화마다 12바이트 랜덤 IV(`SecureRandom`)와 128비트 인증 태그를 사용하도록 올바르게 구현되어 있음
- `JsonObjectConverter` 및 엔티티 매핑(`Members`, `UserCredentials`, `ConnectedAccounts`, `ShowChat`, `MyChat`, `GptChat`) 컴파일 이상 없음
