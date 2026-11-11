# 찹쌀떡 Backend

Ktor 기반 서버입니다. Kotlin CLI 프로젝트이며 `./kotlin test`, `./kotlin build`, `./kotlin run`을 사용합니다 (Windows는 `kotlin.bat`). API 계약은 [docs/api.md](docs/api.md)에 있습니다.

- `auth`: Firebase ID 토큰 검증(Ktor JWT)
- `domain`: 사용자·면접 세션 저장소, PDF 텍스트 추출, AI 연동 인터페이스
- `data`: PostgreSQL/HikariCP 연결 풀, 마이그레이션 실행기, Exposed 저장소 구현. JDBC 트랜잭션은 IO dispatcher에서 실행합니다.
- `transport`: REST 및 WebSocket 경로, 공통 오류 형식. `/health`는 프로세스 생존 확인이며 DB 상태를 나타내지 않습니다.
- `Application.kt`: Ktor 플러그인과 Koin 구성, 리소스 생명주기

## 설정 (환경 변수)

| 변수 | 설명 |
|---|---|
| `DATABASE_URL` | `jdbc:postgresql://localhost:5432/chapssalddeok` |
| `DATABASE_USER`, `DATABASE_PASSWORD` | DB 계정 |
| `DATABASE_MIGRATE` | `false`면 시작 시 마이그레이션을 건너뜀(기본 실행) |
| `FIREBASE_PROJECT_ID` | Firebase 프로젝트 ID. 토큰 issuer/audience 검증에 사용 |
| `GROQ_API_KEY`, `EXAONE_API_KEY` | AI 공급자 키(둘 중 하나만 있어도 동작). 나머지 설정은 `.env.example` 참고 |

설정은 환경 변수 또는 `.env`(로컬)로 넣고, 키를 어디에 어떻게 두는지는 [docs/ops.md](docs/ops.md)에 있습니다.

`DATABASE_URL`이나 `FIREBASE_PROJECT_ID`가 없어도 서버와 `/health`는 뜨지만, `/api/v1` 하위는 503으로 닫힙니다. 비밀값은 소스에 저장하지 마세요.

## 데이터베이스와 마이그레이션

원격 PostgreSQL은 다른 서비스(library)와 공유하므로 이름이 겹치지 않게 분리합니다.

1. 관리자가 `ops/db/setup.sql`을 한 번 실행해 전용 롤 `chapssalddeok_app`과 전용 DB `chapssalddeok`을 만듭니다.
2. 앱은 시작 시 `resources/db/migration/V*.sql`을 자동 적용합니다. 모든 객체는 `chapssalddeok` 스키마 안에만 생기며(public 미사용), 이력은 `chapssalddeok.schema_migrations`에 기록됩니다.
3. 새 변경은 `V003__...sql`처럼 다음 번호로 추가하고 `Migrations.files` 목록에 등록합니다. 적용된 파일은 수정하지 않습니다.

마이그레이션 실행기는 단일 인스턴스를 가정합니다. 테스트는 H2(PostgreSQL 모드)를 사용합니다.

## 현재 구현 범위

`GET /api/v1/me`, 이력서 업로드(PDF 텍스트 추출)·조회·삭제, 이력서 기반 면접 생성, 면접 WebSocket(질문 → 답변 음성 STT → 꼬리질문 → 종료). AI는 Groq(STT·꼬리질문)와 EXAONE(질문 생성)에 무료 한도 안에서 분배합니다([설계](docs/b2-design.md)). 면접이 끝나면 리포트(말 지표, NCS 평가, 찹쌀떡/미역국 판정)를 만들고 이력을 조회할 수 있습니다([설계](docs/b3-design.md)). 전화 면접 예약도 저장·조회할 수 있습니다. 서버 배포(nginx, systemd, `ops/deploy.sh`)는 [docs/ops.md](docs/ops.md)에 있습니다.
