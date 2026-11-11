# 찹쌀떡 API 스펙 (초안)

앱과 서버가 공유하는 계약입니다. 상태 열: ✅ 구현됨 · 🔜 예정(단계). 모든 JSON 필드는 camelCase입니다.

## 공통

- 기본 경로 `/api/v1`. `/health`만 인증 없이 열립니다.
- 인증: `Authorization: Bearer <Firebase ID token>`. 서버가 issuer(`https://securetoken.google.com/<projectId>`)와 audience(projectId)를 검증합니다. WebSocket도 업그레이드 요청에 같은 헤더를 보냅니다.
- 오류 형식(모든 4xx/5xx): `{ "code": "not_found", "message": "..." }`

| HTTP | code | 의미 |
|---|---|---|
| 401 | `unauthorized` | 토큰 없음·만료·변조·대상 불일치 |
| 400 | `invalid_pdf` / `missing_file` | PDF가 아니거나 손상됨 / `file` 필드 없음 |
| 409 | `resume_limit_reached` | 이력서는 사용자당 5개까지 |
| 413 | `payload_too_large` | PDF는 5 MB까지 |
| 422 | `no_text` / `too_many_pages` | 텍스트 없음(스캔본 등) / 20쪽 초과 |
| 404 | `not_found` | 없거나 내 소유가 아님 |
| 503 | `database_unconfigured` / `auth_unconfigured` | 서버 미구성(안전하게 닫힘) |
| 500 | `internal_error` | 예기치 못한 오류 |

## REST

| 상태 | 메서드·경로 | 설명 |
|---|---|---|
| ✅ | `GET /health` | `{ "status": "ok" }` (프로세스 생존만 의미) |
| ✅ | `GET /api/v1/me` | 내 사용자 정보. 첫 호출 시 자동 생성. `{ id, email?, displayName? }` |
| ✅ | `POST /api/v1/interviews` | 면접 세션 생성 → `201 { id, status }` |
| ✅ | `GET /api/v1/interviews/{id}` | 내 세션 조회 |
| ✅ | `POST /api/v1/resumes` | multipart 필드 `file`(PDF). 텍스트를 추출해 저장 → `201 { id, fileName, textLength, createdAt }` |
| ✅ | `GET /api/v1/resumes` | 내 이력서 목록(최신순) |
| ✅ | `GET /api/v1/resumes/{id}` | `{ id, fileName, textLength, createdAt, text }` |
| ✅ | `DELETE /api/v1/resumes/{id}` | `204`. 추출된 텍스트가 함께 삭제됨 |
| 🔜 B2 | `POST /api/v1/interviews` 확장 | 본문 `{ resumeId, jobRole, mode: "MOCK" \| "PHONE" }` |
| 🔜 B3 | `GET /api/v1/interviews/{id}/report` | 판정·지표·질문별 피드백 |
| 🔜 B3 | `GET /api/v1/reports` | 회차별 요약 목록(기록 그래프용) |
| 🔜 B4 | `POST/GET/DELETE /api/v1/phone-schedules` | 전화 면접 예약 |

### 이력서 업로드 규칙
- 원본 PDF는 저장하지 않고 추출한 텍스트만 저장합니다(최대 30,000자). 파일명은 경로를 제거해 저장합니다.
- 추출은 서버에서 동시에 하나씩 처리합니다(저사양 VM 보호). 스캔 이미지 PDF는 지원하지 않습니다.

## WebSocket `GET /ws/interviews/{id}` (🔜 B2)

현재는 연결 확인용 `ping`→`pong`만 구현돼 있습니다(`/ws/interviews`). 아래는 B2에서 확정할 이벤트 초안입니다.

서버 → 앱 (텍스트 프레임, JSON):
- `question` `{ questionId, seq, depth, text }` — 면접관 질문(앱이 TTS로 읽음)
- `filler` `{ text }` — 꼬리질문 생성 대기 중 면접관 멘트
- `transcript` `{ questionId, text }` — 답변 STT 결과
- `finished` `{ reportId }` — 면접 종료, 리포트 준비 중

앱 → 서버:
- `answer.start` `{ questionId }` → 바이너리 프레임(오디오 청크) → `answer.end` `{ questionId, durationMs }`
- `metrics` `{ questionId, posture, gazeFrontRatio }` — 기기 안에서 계산한 지표만 전송(영상은 전송하지 않음)
- `finish` — 면접 종료 요청

## 데이터베이스 격리

같은 PostgreSQL 서버를 다른 서비스(library)와 공유하므로 다음 규칙을 따릅니다.

- 전용 롤 `chapssalddeok_app`, 전용 데이터베이스 `chapssalddeok` (`ops/db/setup.sql`, 관리자가 한 번 실행)
- 모든 테이블은 `chapssalddeok` 스키마 안에만 생성 (public 스키마 미사용). 마이그레이션 이력도 `chapssalddeok.schema_migrations`
- 앱은 시작 시 마이그레이션을 자동 실행합니다(`DATABASE_MIGRATE=false`로 끌 수 있음)
