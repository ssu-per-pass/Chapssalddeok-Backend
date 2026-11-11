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

## systemd 서비스 초안

`/etc/systemd/system/chapssalddeok.service` (배포 단계에서 jar 경로와 실행 방식을 확정합니다):

```ini
[Unit]
Description=Chapssalddeok backend
After=network.target postgresql.service

[Service]
User=ubuntu
WorkingDirectory=/opt/chapssalddeok
EnvironmentFile=/etc/chapssalddeok/chapssalddeok.env
ExecStart=/usr/bin/java -Xms64m -Xmx256m -XX:+UseSerialGC -Xss512k -XX:MaxMetaspaceSize=96m -jar /opt/chapssalddeok/app.jar
Restart=on-failure
NoNewPrivileges=true

[Install]
WantedBy=multi-user.target
```

`systemd`의 `EnvironmentFile`은 `KEY=value` 형식이라 `.env.example`과 호환됩니다(값에 따옴표를 쓰지 마세요).

## 데모 당일 설정

평소에는 무료 한도의 30%를 남겨 둡니다. 시연 당일에만 환경 파일에 `AI_DEMO_MODE=true`를 추가하고 서비스를 재시작하세요.

## 키가 새었을 때
1. 해당 콘솔에서 키를 즉시 폐기하고 새로 발급합니다.
2. 서버의 환경 파일을 갱신하고 서비스를 재시작합니다.
3. git에 올라갔다면 이력에서 지우는 것만으로는 부족하니 키 폐기가 먼저입니다.
