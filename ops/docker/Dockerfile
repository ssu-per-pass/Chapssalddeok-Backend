# 개발 PC에서 만든 executable jar를 그대로 담는 이미지. 서버(OCI, linux/amd64)에서는 빌드하지 않는다.
#   docker build --platform linux/amd64 -f ops/docker/Dockerfile -t chapssalddeok-api:latest .
FROM eclipse-temurin:17-jre-alpine
WORKDIR /app
COPY build/tasks/_Chapssalddeok-Backend_executableJarJvm/Chapssalddeok-Backend-jvm-executable.jar app.jar
EXPOSE 8300
# 컨테이너 mem_limit(360m) 안에 힙 256MB와 메타스페이스·스택이 들어오도록 맞춘다.
ENTRYPOINT ["java", "-Xms64m", "-Xmx256m", "-XX:+UseSerialGC", "-Xss512k", "-XX:MaxMetaspaceSize=96m", "-jar", "/app/app.jar"]
