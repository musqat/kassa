# 빌드 단계. 래퍼로 받은 그래들을 쓴다
FROM amazoncorretto:21-alpine AS build
WORKDIR /build

# 의존성만 먼저 받아 두면 소스만 바뀐 빌드에서 이 층을 다시 쓴다
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle ./gradle
RUN ./gradlew dependencies --no-daemon

COPY src ./src
RUN ./gradlew bootJar --no-daemon -x test

# CDS 아카이브는 풀어 둔 jar 에서만 쓸 수 있음
RUN mv build/libs/*.jar app.jar && java -Djarmode=tools -jar app.jar extract --destination extracted

FROM amazoncorretto:21-alpine
WORKDIR /app

# 이미지에 든 OS 패키지를 보안 패치 버전으로 올림
RUN apk upgrade --no-cache

# 루트로 돌리지 않는다
RUN addgroup -S kassa && adduser -S kassa -G kassa

COPY --from=build /build/extracted ./

# 컨텍스트만 올렸다 내리는 학습 실행으로 읽은 클래스를 CDS 아카이브에 저장
COPY cds-training.yml /tmp/
RUN java -XX:ArchiveClassesAtExit=app.jsa -Xlog:cds=error -Dspring.context.exit=onRefresh \
        -Dspring.profiles.active=prod -Dspring.config.additional-location=file:/tmp/cds-training.yml \
        -jar app.jar \
    && rm /tmp/cds-training.yml

USER kassa

EXPOSE 8080

# 컨테이너에 준 메모리에 맞춰 힙을 잡는다
ENV JAVA_OPTS="-XX:MaxRAMPercentage=70 -Dfile.encoding=UTF-8"

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -XX:SharedArchiveFile=app.jsa -jar app.jar"]
