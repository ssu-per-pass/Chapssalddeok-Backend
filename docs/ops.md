# 운영 설정: 키는 어디에 어떻게 넣나

비밀 값(키·비밀번호)은 **서버 환경 변수로만** 두고, git·앱·채팅에는 넣지 않습니다.

## 어디에 넣나

| 값 | 로컬 개발 | 원격 서버(OCI) | 비고 |
|---|---|---|---|
| `GROQ_API_KEY`, `EXAONE_API_KEY` | `.env` | `/etc/chapssalddeok/chapssalddeok.env` | 비밀. 서버에만 둡니다. |
| `DATABASE_USER`, `DATABASE_PASSWORD` | `.env` | 위와 같은 파일 | 전용 롤 `chapssalddeok_app` |
| `FIREBASE_PROJECT_ID` | `.env` | 위와 같은 파일 | 비밀은 아니고 환경 설정입니다. |
| Firebase `google-services.json` | — | — | **Android 앱** 저장소의 `app/`에 둡니다(앱 연동 단계). |

- 로컬: 저장소 루트의 `.env.example`을 `.env`로 복사해 채웁니다. `.env`는 `.gitignore`에 들어 있어 커밋되지 않습니다.
- 프로세스 환경 변수가 `.env`보다 우선합니다. 다른 위치의 파일을 쓰려면 `APP_ENV_FILE=/경로`를 지정합니다.
- 서버는 시작 로그에 켜진 공급자 이름만 남기고(`AI providers: [...]`), 키 값은 남기지 않습니다.
- 앱에는 키를 넣지 않습니다. 앱은 Firebase 로그인 토큰만 서버로 보냅니다.

## 키 발급

1. **Groq**: [console.groq.com/keys](https://console.groq.com/keys)에서 키를 만들고 `GROQ_API_KEY`에 넣습니다. 한도는 조직 단위라서 키를 여러 개 만들어도 늘지 않습니다. 같은 콘솔에서 실제 무료 한도를 확인하고, 다르면 `GROQ_DAILY_TOKENS`, `GROQ_DAILY_AUDIO_SECONDS`를 맞춥니다.
2. **EXAONE**: [docs.exaone.ai](https://docs.exaone.ai)에서 발급해 `EXAONE_API_KEY`에 넣습니다.
   - 키는 **발급 30일 뒤 만료**됩니다. 최종 발표(12/16) 전에 만료되지 않도록 **12월 10일 전후에 재발급**하세요.
   - 입출력이 학습에 쓰일 수 있습니다(설정에서 거부 가능). 가상 데이터만 쓴다면 허용해도 되지만, 실제 이력서를 넣을 사람이 있으면 `EXAONE_ENABLED=false`로 끄세요. 이 경우 이력서 원문은 EXAONE으로 나가지 않습니다.
3. **Firebase** (앱 연동 때 함께 진행)
   1. Firebase 콘솔에서 프로젝트를 만들고 Authentication → 로그인 방법에서 Google을 켭니다.
   2. 프로젝트 설정 → 일반에서 **프로젝트 ID**를 `FIREBASE_PROJECT_ID`에 넣습니다. 서버는 공개 키로 토큰을 검증하므로 서비스 계정 키는 필요 없습니다.
   3. Android 앱 등록 시 패키지명(`moe.misakachan.chapssalddeok`)과 디버그·릴리스 키스토어의 SHA-1/SHA-256을 입력하고, `google-services.json`을 Android 저장소 `app/`에 넣습니다.

## 원격 서버에 설정 파일 만들기

키를 대화창이나 명령줄 인자에 붙여 넣지 말고, 서버에서 편집기로 직접 입력하세요.

```bash
ssh -i <키 파일 경로> ubuntu@<서버 주소>
```

```bash
sudo install -d -m 750 -o ubuntu -g ubuntu /etc/chapssalddeok
```

```bash
sudo install -m 600 -o ubuntu -g ubuntu /dev/null /etc/chapssalddeok/chapssalddeok.env
```

```bash
nano /etc/chapssalddeok/chapssalddeok.env
```

파일 형식은 `.env.example`과 같습니다. 이 서버는 다른 서비스(library)와 PostgreSQL·메모리를 나눠 쓰므로 `ops/db/setup.sql`로 전용 롤·DB를 먼저 만들어야 합니다.

## 서버 환경 (OCI VM)

- 1GB RAM에 PostgreSQL과 다른 서비스(library 등)가 같이 있습니다. Java는 17(JRE만)이고 JDK·Gradle이 없어서 **빌드는 항상 개발 PC에서** 합니다(`module.yaml`의 `jvm.release: 17`).
- 80/443은 nginx가 쓰고, 이미 다른 사이트 설정이 있습니다. 8100, 8200은 다른 용도로 쓴 적이 있어서 찹쌀떡은 **127.0.0.1:8300**에 묶습니다.
- 서버 환경 파일에는 로컬 `.env`와 달리 DB를 VM 안 주소로 적습니다: `DATABASE_URL=jdbc:postgresql://localhost:5432/chapssalddeok`, `APP_HOST=127.0.0.1`, `APP_PORT=8300`.
- DB 풀은 4개입니다. PostgreSQL `max_connections`는 40이고 library가 최대 16개를 쓰므로 5 이하로 유지합니다.
- PostgreSQL 설정 변경이나 재시작, 다른 사이트의 nginx 파일 수정은 하지 않습니다.

## 첫 배포 순서

모두 서버에서 한 번만 합니다. 이후 배포는 `ops/deploy.sh` 하나로 됩니다.

1. 디렉터리와 환경 파일(위 「원격 서버에 설정 파일 만들기」). 앱 디렉터리도 만듭니다.
   ```bash
   sudo install -d -o ubuntu -g ubuntu /opt/chapssalddeok
   ```
2. DB 준비: `ops/db/setup.sql`(관리자 롤로 한 번). 이미 적용했다면 건너뜁니다.
3. systemd 등록. 개발 PC에서 파일을 올린 뒤 서버에서 실행합니다.
   ```bash
   scp -i <키 파일> ops/systemd/chapssalddeok.service ubuntu@<서버 주소>:/tmp/
   ```
   ```bash
   sudo install -m 644 /tmp/chapssalddeok.service /etc/systemd/system/chapssalddeok.service && sudo systemctl daemon-reload && sudo systemctl enable chapssalddeok
   ```
4. 첫 jar 업로드와 시작: 개발 PC에서 `ops/deploy.sh`를 실행합니다.
   ```bash
   DEPLOY_HOST=ubuntu@<서버 주소> DEPLOY_KEY=<키 파일> ./ops/deploy.sh
   ```
5. nginx: 사용할 서브도메인을 Cloudflare DNS에 추가하고, `ops/nginx/chapssalddeok.conf`(도메인 chapssalddeok.misakachan.moe, 기존 와일드카드 오리진 인증서 사용)를 새 사이트로 등록합니다. 기존 사이트 파일은 건드리지 않습니다. 적용 전에 반드시 검사하고 **reload**(무중단)만 씁니다.
   ```bash
   sudo install -m 644 /tmp/chapssalddeok.conf /etc/nginx/sites-available/chapssalddeok && sudo ln -s /etc/nginx/sites-available/chapssalddeok /etc/nginx/sites-enabled/chapssalddeok
   ```
   ```bash
   sudo nginx -t && sudo systemctl reload nginx
   ```
6. 확인: 서버에서 `curl http://127.0.0.1:8300/health`, 밖에서 `https://<서브도메인>/health`.

문제가 생기면 `journalctl -u chapssalddeok -n 100`을 봅니다. 이전 jar는 `/opt/chapssalddeok/app.jar.prev`에 남아 있어서 되돌릴 수 있습니다.

`systemd`의 `EnvironmentFile`은 `KEY=value` 형식이라 `.env.example`과 호환됩니다(값에 따옴표를 쓰지 마세요). 서비스는 `MemoryMax=400M`으로 제한되어 있어, 메모리를 넘기면 이 서비스만 재시작됩니다.

## 데모 당일 설정

평소에는 무료 한도의 30%를 남겨 둡니다. 시연 당일에만 환경 파일에 `AI_DEMO_MODE=true`를 추가하고 서비스를 재시작하세요.

## 키가 새었을 때
1. 해당 콘솔에서 키를 즉시 폐기하고 새로 발급합니다.
2. 서버의 환경 파일을 갱신하고 서비스를 재시작합니다.
3. git에 올라갔다면 이력에서 지우는 것만으로는 부족하니 키 폐기가 먼저입니다.

## Docker 묶음으로 운영 (2026-11-12부터)

서버는 프로젝트마다 Docker 묶음을 따로 두고 시연 때 하나만 켭니다(`/srv/stacks/README.md`). 찹쌀떡은 앱과 전용 Postgres 컨테이너로 돌고, 위의 호스트 PostgreSQL·systemd 서비스 절차는 더 이상 쓰지 않습니다.

- 켜기: `/srv/stacks/switch.sh chapssalddeok`, 끄기: `switch.sh none`. 외부 접속은 그대로 호스트 nginx 443 → `127.0.0.1:8300`입니다.
- 설정: 서버 `/srv/stacks/chapssalddeok/.env`(chmod 600)에 DB와 앱 변수를 함께 둡니다. 견본은 `ops/docker/compose.yml` 머리말.
- 새 버전 올리기: PC에서 `ops/deploy.sh`의 빌드 단계로 jar를 만든 뒤 `docker build --platform linux/amd64 -f ops/docker/Dockerfile -t chapssalddeok-api:latest .`, `docker save chapssalddeok-api:latest | ssh <서버> docker load`, 서버에서 `docker compose -f /srv/stacks/chapssalddeok/compose.yml -p chapssalddeok up -d api`.
- `docker compose down -v`는 쓰지 않습니다(DB 볼륨이 지워집니다).
