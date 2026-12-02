# MembersSecurity (인증 서버 - 8086 포트)
# jar는 플랫폼과 무관하므로 Gradle 빌드는 러너 플랫폼에서 돌린다(arm64 이미지를 만들 때 에뮬레이션으로 느려지지 않게)
FROM --platform=$BUILDPLATFORM eclipse-temurin:17-jdk AS builder
WORKDIR /workspace

COPY gradlew gradlew
COPY gradle/ gradle/
COPY settings.gradle settings.gradle

COPY backend/EntityCom/ backend/EntityCom/
COPY backend/MembersSecurity/ backend/MembersSecurity/

# settings.gradle에 포함된 나머지 모듈 - 빌드 불필요하나 Gradle 설정 평가 시 디렉토리 필요
RUN mkdir -p backend/AgentProgram backend/ProgramLog && \
    printf 'plugins { id "java" }\n' > backend/AgentProgram/build.gradle && \
    printf 'plugins { id "java" }\n' > backend/ProgramLog/build.gradle

RUN chmod +x gradlew && ./gradlew :MembersSecurity:bootJar --no-daemon

FROM amazoncorretto:17-alpine-jdk
COPY --from=builder /workspace/backend/MembersSecurity/build/libs/*.jar app.jar
EXPOSE 8086
# 실행 시 필요한 환경변수: CHAT_ENCRYPT_KEY_V2 (base64 32바이트, 닉네임·채팅 컬럼 암호화 키)
# 없으면 서버가 시작하지 않는다(AesEncryptConverter). 이미지에 값을 굽지 말고 실행할 때 이름만 넘긴다:
#   docker run -e CHAT_ENCRYPT_KEY_V2 ...        (값은 실행하는 셸의 환경변수에서 읽음)
#   compose: environment: [CHAT_ENCRYPT_KEY_V2]  또는  CHAT_ENCRYPT_KEY_V2: ${CHAT_ENCRYPT_KEY_V2:?not set}
# MembersSecurity와 JO_GPT_PROGRAM은 반드시 같은 값을 써야 서로 저장한 데이터를 읽을 수 있다.
# -Dspring.config.location=classpath:/com/example/memberssecurity/ 이 경로에서만 yml을 찾아라하고 스프링에 알려주는 것이다.
ENTRYPOINT ["java", "-jar", "-Dspring.config.name=membersSecurity-application", "/app.jar"]
