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
| 400 | `invalid_mode` / `invalid_job_role` / `bad_request` | 면접 생성 요청 검증 실패 / 본문 형식 오류 |
| 409 | `resume_limit_reached` | 이력서는 사용자당 5개까지 |
| 413 | `payload_too_large` | PDF는 5 MB까지 |
| 422 | `no_text` / `too_many_pages` | 텍스트 없음(스캔본 등) / 20쪽 초과 |
| 404 | `not_found` | 없거나 내 소유가 아님 |
| 503 | `database_unconfigured` / `auth_unconfigured` / `ai_unconfigured` | 서버 미구성(안전하게 닫힘) |
| 503 | `ai_unavailable` | 무료 한도 소진·공급자 장애로 질문을 만들 수 없음 |
| 500 | `internal_error` | 예기치 못한 오류 |

## REST

| 상태 | 메서드·경로 | 설명 |
|---|---|---|
| ✅ | `GET /health` | `{ "status": "ok" }` (프로세스 생존만 의미) |
| ✅ | `GET /api/v1/me` | 내 사용자 정보. 첫 호출 시 자동 생성. `{ id, email?, displayName? }` |
| ✅ | `POST /api/v1/interviews` | 본문 없음: 빈 세션 생성(연결 확인용). 본문 `{ resumeId, jobRole?, mode? }`: 이력서로 기본 질문 5개를 확보해 세션 생성 → `201 { id, status, resumeId, jobRole, mode }` |
| ✅ | `GET /api/v1/interviews/{id}` | 내 세션 조회 |
| ✅ | `POST /api/v1/resumes` | multipart 필드 `file`(PDF). 텍스트를 추출해 저장 → `201 { id, fileName, textLength, createdAt }` |
| ✅ | `GET /api/v1/resumes` | 내 이력서 목록(최신순) |
| ✅ | `GET /api/v1/resumes/{id}` | `{ id, fileName, textLength, createdAt, text }` |
| ✅ | `DELETE /api/v1/resumes/{id}` | `204`. 추출된 텍스트가 함께 삭제됨 |
| 🔜 B3 | `GET /api/v1/interviews/{id}/report` | 판정·지표·질문별 피드백 |
| 🔜 B3 | `GET /api/v1/reports` | 회차별 요약 목록(기록 그래프용) |
| 🔜 B4 | `POST/GET/DELETE /api/v1/phone-schedules` | 전화 면접 예약 |

### 이력서 업로드 규칙
- 원본 PDF는 저장하지 않고 추출한 텍스트만 저장합니다(최대 30,000자). 파일명은 경로를 제거해 저장합니다.
- 추출은 서버에서 동시에 하나씩 처리합니다(저사양 VM 보호). 스캔 이미지 PDF는 지원하지 않습니다.

## WebSocket `GET /ws/interviews/{id}` ✅

`Authorization: Bearer` 헤더로 연결합니다. 모든 텍스트 프레임은 JSON이고 `type` 필드로 종류를 구분합니다. 재연결하면 아직 답하지 않은 첫 질문부터 이어집니다. 이미 끝난 세션은 마지막 질문을 다시 보내지 않고 `finished`로 닫힙니다.

서버 → 앱:

| type | 필드 | 설명 |
|---|---|---|
| `question` | `questionId, seq, depth, number, total, text` | 면접관 질문(앱이 TTS로 읽음). 꼬리질문은 `depth`가 1~2이고 `number`는 기본 질문 번호와 같음 |
| `transcript` | `questionId, text` | 답변 STT 결과(말버릇이 남도록 전사) |
| `filler` | `text` | 꼬리질문 준비가 1.5초를 넘길 때 면접관 멘트 |
| `degraded` | `reason` | 한도·장애로 꼬리질문을 생략하고 진행(`follow_up_unavailable`). 연결당 한 번 |
| `finished` | — | 면접 종료 |
| `error` | `code, message` | 아래 표 |

앱 → 서버:

| type | 필드 | 설명 |
|---|---|---|
| `answer.start` | `questionId` | 현재 질문에 대한 답변 녹음 시작 |
| (바이너리) | — | **16kHz·모노·16bit PCM** 원시 데이터를 약 20~40KB씩 보냄(WAV 헤더는 서버가 붙임) |
| `answer.end` | `questionId, durationMs?` | 답변 종료 → 서버가 STT를 수행 |
| `metrics` | `questionId, posture?, gazeFrontRatio?` | 기기에서 계산한 지표. 영상은 보내지 않음. 현재는 수신만 하고 리포트(B3)에서 사용 |
| `finish` | — | 면접 조기 종료 |

소켓 `error` 코드:

| code | 의미 |
|---|---|
| `not_found` | 세션이 없거나 내 것이 아님(연결이 닫힘) |
| `session_busy` | 동시 면접 한도 초과(서버 2개, 사용자당 1개). 연결이 닫힘 |
| `ai_unconfigured` / `no_questions` | AI 미구성 / 질문 없는 세션. 연결이 닫힘 |
| `wrong_question` | 현재 질문이 아니거나 녹음 중이 아님 |
| `answer_empty` | 녹음이 너무 짧음(약 0.3초 미만). 같은 질문에 다시 답변 |
| `answer_too_long` | 답변 120초 초과. 그 뒤 데이터는 버리고 거기까지만 처리 |
| `stt_unavailable` | 음성 인식 불가. 같은 질문에 다시 답변 |
| `bad_event` | 알 수 없는 메시지 |

연결이 5분간 조용하면 서버가 닫습니다. 꼬리질문은 질문당 최대 2단계, 면접당 최대 4개입니다.

## 데이터베이스 격리

같은 PostgreSQL 서버를 다른 서비스(library)와 공유하므로 다음 규칙을 따릅니다.

- 전용 롤 `chapssalddeok_app`, 전용 데이터베이스 `chapssalddeok` (`ops/db/setup.sql`, 관리자가 한 번 실행)
- 모든 테이블은 `chapssalddeok` 스키마 안에만 생성 (public 스키마 미사용). 마이그레이션 이력도 `chapssalddeok.schema_migrations`
- 앱은 시작 시 마이그레이션을 자동 실행합니다(`DATABASE_MIGRATE=false`로 끌 수 있음)
