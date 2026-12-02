# JO-GPT 서버 배포 (jogpt.agentcloudllm.me)

OCI arm64 서버(`129.154.200.67`, ubuntu)에서 80·443은 이미 `ai-office-server`의 proxy(nginx 컨테이너)가 쓰고, 영화관(`movie.agentcloudllm.me`)도 그 proxy에 붙어 있습니다. JO-GPT도 **ai-office 저장소 파일을 고치지 않고** 덮어쓰기 파일만 더해 같은 proxy에 붙입니다.

```
인터넷 ─ 80·443 ─ ai-office proxy ─┬─ edge        ─ ai-office app     (그대로)
                                     ├─ movie-edge  ─ movie-app         (그대로)
                                     └─ jogpt-edge  ─ jo-gpt-front ─┬─ /contents/·/alert/  → jo-gpt-program (GPT 서버)
                                                                      ├─ /login/·/auth/ 등  → members-security (인증 서버)
                                                                      └─ 그 밖               → 화면(React)
                                                     (mysql·redis·chroma는 JO-GPT compose 안에서만 보임)
```
- 공유 proxy에 붙는 건 화면 컨테이너 하나뿐입니다. 경로별 API 분배는 그 안의 nginx(`nginx/jogpt-front.conf`)가 합니다.
- 화면과 API가 같은 주소라 쿠키(SameSite=Lax)·CORS를 따로 맞출 필요가 없습니다.
- proxy 설정은 `resolver` + 변수로 JO-GPT를 찾습니다. JO-GPT가 꺼져 있어도 proxy는 정상 시작합니다(이 주소만 502).
- 이미지는 GitHub Actions가 arm64로 만들어 Docker Hub에 올리고, 서버는 받기만 합니다(서버 메모리로 Gradle 빌드를 돌리지 않음).

| 파일 | 쓰는 곳 |
|---|---|
| `../.github/workflows/docker-publish.yml` | GitHub: `ai` 푸시 때 `alstkdwh24/jogpt-auth`·`jogpt-api`·`jogpt-front` arm64 이미지를 올린다 |
| `docker-compose.yml` | 서버 `~/JO-GPT/deploy`: 앱 3개 + MySQL·Redis·Chroma |
| `nginx/jogpt-front.conf` | 화면 컨테이너 안 nginx: 경로별로 API 서버에 나눠 준다 |
| `shared-proxy/ai-office-proxy.override.yml` | ai-office-server: proxy에 `jogpt-edge`와 JO-GPT nginx 설정을 더한다 |
| `shared-proxy/jogpt-http.conf` / `jogpt-https.conf` | 인증서 받기 전 / 받은 뒤 공유 proxy 설정(요청 횟수 제한 포함) |
| `env.example`, `app.env.example` | 서버에 만들 변수 파일의 이름 목록(값 없음) |

## 순서 (서버 홈 폴더에 `ai-office-server`, `Movie_Project`, `JO-GPT`가 나란히 있다고 가정)

### 0. 미리 할 일 (서버 밖)
1. **DNS**: 도메인 DNS에 A 레코드 `jogpt` → `129.154.200.67`을 추가합니다. 확인: `nslookup jogpt.agentcloudllm.me`
2. **Docker Hub 토큰**: GitHub 저장소 `alstkdwh24/JO-GPT` > Settings > Secrets and variables > Actions에 `DOCKERHUB_USERNAME`, `DOCKERHUB_TOKEN`(Docker Hub > Account settings > Personal access tokens, Read & Write)을 넣습니다. 영화관 저장소에 넣은 것과 같은 값이어도 됩니다.
3. **이미지 올리기**: 이 브랜치를 `ai`에 머지하면 Actions가 이미지 3개를 올립니다(GPT 서버 이미지는 arm64 에뮬레이션 단계가 있어 10분 이상 걸릴 수 있음). 머지 전에 올려 보려면 Actions 탭에서 `docker-publish`를 이 브랜치로 수동 실행합니다.
4. **Gemini 키**: 아래 "Gemini 비용 보호"대로 이 서버 전용 키를 만듭니다.

### 1. 저장소 받기와 네트워크
```bash
cd ~ && git clone https://github.com/alstkdwh24/JO-GPT.git && cd JO-GPT/deploy
docker network create jogpt-edge       # 처음 한 번만. 두 compose 어느 쪽도 소유하지 않게 따로 만든다
free -h                                  # 남은 메모리 확인. JO-GPT 전체 한도 합은 약 2.5GB(아래 "메모리")
```

### 2. 변수 파일 만들기 (값은 서버에서만 넣는다)
```bash
cp env.example .env           # DB·Redis 비밀번호, 주소, 이미지 태그
cp app.env.example app.env    # Gemini 키, JWT 비밀값 등
chmod 600 .env app.env
nano .env && nano app.env
```
`.env`의 DB·Redis 비밀번호는 새로 정합니다(`openssl rand -base64 24`). 두 파일과 `config/`는 `deploy/.gitignore`에 있어 커밋되지 않습니다.

### 3. 앱 설정 파일 넣기
앱 설정 파일은 저장소에 없습니다(루트 `.gitignore`가 `*.yml`·`*.properties`를 제외). 로컬 PC의 파일을 서버 `~/JO-GPT/deploy/config/`에 **아래 이름으로** 올립니다.

| 로컬 파일 | 서버 위치 |
|---|---|
| `backend/JO_GPT_PROGRAM/src/main/resources/application.yml` | `config/jogpt-application.yml` |
| `backend/MembersSecurity/src/main/resources/membersSecurity-application.properties` | `config/membersSecurity-application.properties` |

```powershell
# 로컬 PC(PowerShell, 저장소 루트)에서
ssh ubuntu@129.154.200.67 "mkdir -p ~/JO-GPT/deploy/config"
scp backend/JO_GPT_PROGRAM/src/main/resources/application.yml ubuntu@129.154.200.67:~/JO-GPT/deploy/config/jogpt-application.yml
scp backend/MembersSecurity/src/main/resources/membersSecurity-application.properties ubuntu@129.154.200.67:~/JO-GPT/deploy/config/
```
- DB·Redis·Chroma 주소와 계정, 공개 주소(`FRONTEND_URL` 등)는 `docker-compose.yml`의 `environment`가 덮어쓰므로 설정 파일을 고치지 않아도 됩니다.
- 설정 파일에 비밀값을 직접 적어 둔 곳이 있다면 `${이름}`으로 바꾸고 값은 `app.env`에 넣습니다.
- **`spring.jpa.hibernate.ddl-auto`**: 새 DB라 처음에는 테이블을 만들어야 합니다. 두 설정 파일 값이 `update`인지 확인합니다. `create`·`create-drop`은 데이터를 지우므로 쓰지 않습니다.

### 4. JO-GPT 띄우기
```bash
cd ~/JO-GPT/deploy
docker compose config --quiet && echo OK     # 변수 빠진 게 있으면 여기서 이름을 알려 준다
docker compose pull                          # Docker Hub의 arm64 이미지를 받는다. 서버에서 빌드하지 않는다
docker compose up -d --no-build
docker compose ps
docker compose logs -f --tail=100 jo-gpt-program members-security   # Started ... 가 보이면 Ctrl+C
curl -sI http://127.0.0.1:18090/ | head -1                           # 화면: 200
curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1:18090/login/myInfo   # 인증 서버까지 닿으면 401 등(502가 아니면 됨)
```

### 5. ai-office proxy에 붙이기 (HTTP)
`~/ai-office-server/.env`의 `COMPOSE_FILE` 끝(영화관 덮어쓰기 뒤)에 이어 붙이고 모드를 정합니다.
```
COMPOSE_FILE=docker-compose.yml:docker-compose.vm.yml:../Movie_Project/docker/shared-proxy/ai-office-proxy.override.yml:../JO-GPT/deploy/shared-proxy/ai-office-proxy.override.yml
JOGPT_NGINX_MODE=http
```
```bash
cd ~/ai-office-server
docker compose config --quiet && echo OK          # 합친 설정에 오류가 없는지 먼저 확인
docker compose up -d --no-deps proxy              # proxy만 다시 만든다(ai-office·영화관이 몇 초 끊김)
docker compose exec proxy nginx -t                # 설정 확인
curl -sI https://agentcloudllm.me | head -1       # ai-office 그대로인지
curl -sI https://movie.agentcloudllm.me/auth/login | head -1   # 영화관 그대로인지
curl -sI http://jogpt.agentcloudllm.me/ | head -1
```

### 6. 인증서 받기 (ai-office의 certbot 사용)
```bash
cd ~/ai-office-server
docker compose run --rm --no-deps --entrypoint certbot certbot certonly --webroot -w /var/www/certbot \
  -d jogpt.agentcloudllm.me --email 이메일 --agree-tos --no-eff-email --non-interactive --dry-run
```
`--dry-run`이 성공하면 `--dry-run`을 빼고 한 번 더 실행해 실제 인증서를 받습니다.

### 7. HTTPS로 바꾸기
`~/ai-office-server/.env`에서 `JOGPT_NGINX_MODE=https`로 바꿉니다.
```bash
docker compose up -d --no-deps proxy
curl -sI https://jogpt.agentcloudllm.me/ | head -1
curl -sI https://agentcloudllm.me | head -1
curl -sI https://movie.agentcloudllm.me/auth/login | head -1
```
**인증서를 받기 전에 https로 바꾸면 proxy가 시작하지 못해 ai-office·영화관도 멈춥니다.** 반드시 6단계 뒤에 합니다.

브라우저에서 `https://jogpt.agentcloudllm.me` → 회원가입 → 로그인 → 채팅 한 번까지 확인합니다.

### 8. 소셜 로그인 (선택)
아이디·비밀번호 로그인은 위까지로 됩니다. 소셜 로그인을 쓰려면 각 개발자 콘솔에 리다이렉트 주소 `https://jogpt.agentcloudllm.me/login/oauth2/code/{google|kakao|naver|github}`를 추가하고, `app.env`의 해당 ID·비밀값과 `*_URL`을 채운 뒤 `docker compose up -d members-security`로 다시 띄웁니다. 콘솔에 등록하지 않은 제공자 버튼은 시연 때 누르지 않습니다.

## 새 버전 배포와 되돌리기
- 새 버전: `ai`에 머지되면 CI가 이미지를 올리므로 서버에서 `cd ~/JO-GPT && git pull && cd deploy && docker compose pull && docker compose up -d --no-build`. (`git pull`은 nginx·compose 설정이 바뀌었을 때를 위해)
- 되돌리기: `deploy/.env`에 `JOGPT_TAG=<이전 커밋 SHA>`를 넣고 `docker compose pull && docker compose up -d --no-build`.
- 공유 proxy에서 떼기: `~/ai-office-server/.env`의 `COMPOSE_FILE`에서 JO-GPT 경로를 지우고 `docker compose up -d --no-deps proxy`. 그다음 `cd ~/JO-GPT/deploy && docker compose down`(볼륨과 `jogpt-edge` 네트워크는 남습니다). **`down -v`는 DB를 지우므로 쓰지 않습니다.**

## Gemini 비용 보호
공개 주소에서 누구나 가입해 채팅할 수 있으므로 세 겹으로 막습니다.
1. **회원만**: 채팅 API(`/contents/**`)는 로그인한 회원만 부를 수 있습니다(앱 코드, 그대로).
2. **nginx 횟수 제한** (`shared-proxy/jogpt-*.conf`, 접속 IP 기준)

   | 대상 | 한도 | 넘으면 |
   |---|---|---|
   | `/contents/` 아래 POST(채팅·검색·문서 저장 등 Gemini 호출) | 분당 6개, 연속 3개까지 바로 | 429 |
   | `/login/signUp` | 분당 1개, 연속 2개까지 바로 | 429 |
   | `/login/auth/login` | 분당 10개, 연속 5개까지 바로 | 429 |
   | 그 밖(화면·목록 조회 등) | 초당 20개, 순간 200개까지 | 429 |

   알림 SSE(`/contents/notifications`, `/alert/`)는 오래 열어 두는 연결이라 Gemini 한도에서 뺐습니다. 한도를 바꾸려면 conf의 `rate`·`burst`를 고치고 proxy를 다시 만듭니다.
3. **Google 쪽 상한** (서버 밖, 직접 설정)
   - Google AI Studio / Cloud 콘솔에서 **이 서버 전용 API 키**를 새로 만듭니다(로컬 키와 나눠 두면 문제 때 이 키만 끊을 수 있음). API 제한을 Generative Language API만으로 겁니다.
   - Cloud 콘솔 > API 및 서비스 > Generative Language API > 할당량에서 분당·일일 요청 수를 시연에 맞게 낮춥니다.
   - 결제 계정에 예산 알림(예: 월 5,000원)을 겁니다. 무료 등급 키라면 무료 한도를 넘으면 429로 막힙니다.
- 키는 `app.env`에만 둡니다. 코드·설정 파일·로그·커밋에 쓰지 않습니다. 응답 길이(`maxOutputTokens`)와 타임아웃은 앱 코드의 값을 그대로 씁니다.

## 메모리
`docker-compose.yml`의 `mem_limit` 합은 약 2.5GB입니다(GPT 서버 768MB, 인증 서버·MySQL·Chroma 각 512MB, Redis 128MB, 화면 64MB). Java 힙은 한도의 70%까지만 씁니다. `free -h`로 남은 메모리가 부족하면 먼저 알려 주세요. 메모리가 모자라 컨테이너가 죽으면 `docker compose ps`에 재시작 횟수가 늘어나고 `docker compose logs`에 `OutOfMemoryError`가 남습니다.

## 주의
- ai-office 쪽 `COMPOSE_FILE`을 바꾼 뒤에는 ai-office를 배포할 때도 이 덮어쓰기가 함께 읽힙니다. **JO-GPT 폴더를 옮기거나 지우거나 `jogpt-edge` 네트워크를 지우면 ai-office proxy가 다시 시작하지 못하므로**, 그 전에 위 "공유 proxy에서 떼기"를 합니다.
- ai-office의 `nginx/init-letsencrypt.sh`를 다시 실행하며 `certbot/` 폴더를 지웠다면 6단계를 다시 합니다.
- Chroma는 인증이 없으므로 포트를 열지 않습니다(compose 안에서만 접속).
