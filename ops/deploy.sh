#!/usr/bin/env bash
# 개발 PC에서 jar를 빌드해 서버에 올리고 서비스를 재시작한다. VM에는 JDK·Gradle이 없고 1GB뿐이라 빌드는 항상 로컬에서 한다.
#
#   DEPLOY_HOST=ubuntu@서버주소 DEPLOY_KEY=~/.ssh/키파일 ./ops/deploy.sh
#
# 서버 주소와 키 경로는 저장소에 적지 않는다. 처음 한 번 해야 할 서버 설정(디렉터리, 환경 파일, systemd, nginx)은 docs/ops.md를 따른다.
set -euo pipefail

: "${DEPLOY_HOST:?DEPLOY_HOST=user@host 를 지정하세요}"
: "${DEPLOY_KEY:?DEPLOY_KEY=ssh 키 파일 경로를 지정하세요}"
APP_PORT="${APP_PORT:-8300}"
SSH=(ssh -i "$DEPLOY_KEY" -o BatchMode=yes "$DEPLOY_HOST")

cd "$(dirname "$0")/.."

KOTLIN=./kotlin
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) KOTLIN=./kotlin.bat ;; esac

echo "== 테스트"
"$KOTLIN" test

echo "== jar 빌드"
"$KOTLIN" package -f executable-jar
JAR="$(ls build/tasks/_Chapssalddeok-Backend_executableJarJvm/*-executable.jar | head -n 1)"
echo "   $JAR ($(du -h "$JAR" | cut -f1))"

echo "== 업로드"
scp -i "$DEPLOY_KEY" "$JAR" "$DEPLOY_HOST:/opt/chapssalddeok/app.jar.new"

echo "== 교체와 재시작"
# 이전 jar를 app.jar.prev 로 남겨 두어 문제가 생기면 바로 되돌릴 수 있다.
"${SSH[@]}" "cd /opt/chapssalddeok && { [ -f app.jar ] && cp -f app.jar app.jar.prev || true; } && mv -f app.jar.new app.jar && sudo systemctl restart chapssalddeok"

echo "== 상태 확인"
for i in $(seq 1 20); do
  if "${SSH[@]}" "curl -fsS http://127.0.0.1:${APP_PORT}/health" >/dev/null 2>&1; then
    echo "   정상 (health 200)"
    exit 0
  fi
  sleep 2
done
echo "!! 40초 안에 health가 응답하지 않았습니다. 로그: ssh로 접속해 journalctl -u chapssalddeok -n 50" >&2
echo "   되돌리기: cd /opt/chapssalddeok && mv -f app.jar.prev app.jar && sudo systemctl restart chapssalddeok" >&2
exit 1
