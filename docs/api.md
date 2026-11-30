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
| 400 | `invalid_question_count` / `invalid_questions` | `questionCount`가 1~7 밖 / `questions`가 비었거나 7개 초과, 또는 300자 넘는 질문 |
| 400 | `invalid_profile` | 프로필 필드가 너무 길거나 이메일 형식이 틀림 |
| 409 | `resume_limit_reached` | 이력서는 사용자당 5개까지 |
| 413 | `payload_too_large` | PDF는 5 MB까지 |
| 422 | `no_text` / `too_many_pages` | 텍스트 없음(스캔본 등) / 20쪽 초과 |
| 404 | `not_found` | 없거나 내 소유가 아님 |
| 503 | `database_unconfigured` / `auth_unconfigured` / `ai_unconfigured` | 서버 미구성(안전하게 닫힘) |
| 503 | `ai_unavailable` | 무료 한도 소진·공급자 장애로 질문을 만들 수 없음 / 리포트 내용 평가를 할 수 없음(나중에 재시도하거나 `partial=true`) |
| 400 | `invalid_schedule_time` | `scheduledAt` 형식이 틀렸거나 1분~30일 범위 밖 |
| 409 | `schedule_limit_reached` / `schedule_not_available` | 대기 중인 예약이 10개 / 이미 시작된 예약으로 면접을 만들려 함 |
| 409 | `not_finished` | 끝나지 않은 면접의 리포트를 요청함 |
| 422 | `no_answers` | 답변이 하나도 없어 리포트를 만들 수 없음 |
| 404 | `report_not_found` | 아직 리포트가 만들어지지 않음 |
| 500 | `internal_error` | 예기치 못한 오류 |

## REST

| 상태 | 메서드·경로 | 설명 |
|---|---|---|
| ✅ | `GET /health` | `{ "status": "ok" }` (프로세스 생존만 의미) |
| ✅ | `GET /api/v1/me` | 내 사용자 정보. 첫 호출 시 자동 생성. `{ id, email?, displayName?, jobRole?, careerLevel?, jobStatus? }` |
| ✅ | `PATCH /api/v1/me` | 프로필 수정. 본문 `{ displayName?, email?, jobRole?, careerLevel?, jobStatus? }`. 보낸 필드만 바뀌고 빈 문자열은 값을 지움(앞뒤 공백은 제거). 길이: 이름 100, 이메일 320, 직무 100, 경력·구직 상태 50자 → `200`(바뀐 사용자 정보). 다시 로그인해도 수정한 값은 유지됨 |
| ✅ | `POST /api/v1/interviews` | 본문 없음: 빈 세션 생성(연결 확인용). 본문은 아래 "면접 만들기" 참고 → `201 { id, status, resumeId, jobRole, mode, followUp }` |
| ✅ | `GET /api/v1/interviews/{id}` | 내 세션 조회 |
| ✅ | `POST /api/v1/resumes` | multipart 필드 `file`(PDF)과 선택 필드 `jobRole`(이 이력서로 지원하는 직무, 100자까지). 텍스트를 추출해 저장 → `201 { id, fileName, textLength, createdAt, jobRole }` |
| ✅ | `GET /api/v1/resumes` | 내 이력서 목록(최신순) |
| ✅ | `GET /api/v1/resumes/{id}` | `{ id, fileName, textLength, createdAt, text, jobRole }` |
| ✅ | `PATCH /api/v1/resumes/{id}` | 본문 `{ jobRole }`. 빈 값이나 `null`은 직무를 지움 → `200`(이력서 요약). 100자 초과는 `400 invalid_job_role` |
| ✅ | `DELETE /api/v1/resumes/{id}` | `204`. 추출된 텍스트가 함께 삭제됨 |
| ✅ | `POST /api/v1/interviews/{id}/report` | 끝난 면접의 리포트 생성. 새로 만들면 `201`, 이미 있으면 `200`으로 같은 리포트. `?partial=true`는 AI 내용 평가 없이 말하기·태도 점수만으로 생성 |
| ✅ | `GET /api/v1/interviews/{id}/report` | 만들어 둔 리포트 조회(없으면 `404 report_not_found`) |
| ✅ | `GET /api/v1/interviews` | 내 면접 이력(최신순, `?limit=` 기본 30·최대 100). 리포트가 있으면 판정·점수·지표를 함께 줌(기록 그래프용) |
| ✅ | `POST /api/v1/phone-schedules` | 전화 면접 예약. 본문 `{ resumeId, jobRole?, scheduledAt }`(`scheduledAt`은 오프셋이 있는 ISO-8601, 지금부터 1분~30일 뒤) → `201 { id, resumeId, jobRole, scheduledAt(UTC), status: "scheduled", sessionId: null }`. 대기 중인 예약은 사용자당 10개까지 |
| ✅ | `GET /api/v1/phone-schedules` | 내 예약을 시각 순으로. `?status=scheduled`처럼 거를 수 있음. 앱은 기기를 바꾸거나 재설치했을 때 이 목록으로 알람을 다시 등록 |
| ✅ | `DELETE /api/v1/phone-schedules/{id}` | `204`. 앱은 로컬 알람도 함께 취소 |

### 면접 만들기
`POST /api/v1/interviews` 본문(모두 선택):

| 필드 | 기본값 | 설명 |
|---|---|---|
| `resumeId` | — | 이 이력서로 기본 질문을 만듦. `questions`가 없으면 필수 |
| `jobRole` | 이력서의 `jobRole` | 비우면 이력서에 저장한 직무를 씀 |
| `mode` | `MOCK` | `MOCK` 또는 `PHONE` |
| `scheduleId` | — | 전화 면접 예약으로 시작할 때 |
| `questionCount` | `5` | 기본 질문 수 1~7(앱은 3/5/7). 같은 이력서·직무는 7개를 한 번에 만들어 두고 앞에서부터 잘라 씀 |
| `followUp` | `true` | `false`면 답변 뒤 꼬리질문 없이 다음 기본 질문으로 넘어감(LLM 호출도 없음) |
| `questions` | — | 직접 정한 질문 1~7개(각 300자까지). 있으면 질문 생성을 건너뛰고 이 순서대로 묻는다. 리포트의 "이 질문 다시 연습하기"에 씀. 이때 `resumeId`는 없어도 됨 |

서버는 푸시를 보내지 않습니다. 알람과 통화 화면은 앱(AlarmManager + Foreground Service)이 예약 시각에 직접 띄웁니다. 시각이 되면 앱이 `POST /interviews`를 `{ resumeId, jobRole, mode: "PHONE", scheduleId }`로 호출하고, 서버는 예약을 `started`로 바꾸며 `sessionId`를 연결합니다. 같은 예약으로 두 번 시작하면 `409 schedule_not_available`입니다. 이후는 모의 면접과 같은 WebSocket 흐름입니다.

### 이력서 업로드 규칙
- 원본 PDF는 저장하지 않고 추출한 텍스트만 저장합니다(최대 30,000자). 파일명은 경로를 제거해 저장합니다.
- 추출은 서버에서 동시에 하나씩 처리합니다(저사양 VM 보호). 스캔 이미지 PDF는 지원하지 않습니다.

## WebSocket `GET /ws/interviews/{id}` ✅

`Authorization: Bearer` 헤더로 연결합니다. 모든 텍스트 프레임은 JSON이고 `type` 필드로 종류를 구분합니다. 재연결하면 아직 답하지 않은 첫 질문부터 이어집니다. 이미 끝난 세션은 마지막 질문을 다시 보내지 않고 `finished`로 닫힙니다.

서버 → 앱:

| type | 필드 | 설명 |
|---|---|---|
| `question` | `questionId, seq, depth, number, total, text, lead?` | 면접관 질문(앱이 TTS로 읽음). 꼬리질문은 `depth`가 1~2이고 `number`는 기본 질문 번호와 같음. `lead`는 질문 앞에 붙는 면접관의 짧은 반응으로 지원자가 모른다고 답했을 때만 온다("괜찮아요, 조금 다르게 여쭤볼게요." 등). 모른다는 답이 이어지면 같은 질문을 되풀이하지 않고 다음 기본 질문으로 넘어간다 |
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
| `metrics` | `questionId, posture?, gazeFrontRatio?` | 기기에서 계산한 지표. 영상은 보내지 않음. 두 값 모두 0.0~1.0 비율(자세가 바른 시간 비율, 정면 응시 비율)이고, 질문별로 저장해 리포트에서 평균을 냄. 다른 세션의 `questionId`는 무시 |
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

같은 면접에 다시 연결하면(네트워크가 끊긴 뒤 등) 이전 연결을 닫고 이어서 진행하며 `session_busy`가 되지 않습니다. 동시 면접 한도는 연결 수가 아니라 면접 수로 셉니다.

연결이 5분간 조용하면 서버가 닫습니다. 꼬리질문은 질문당 최대 2단계, 면접당 최대 4개입니다.

## 리포트

면접이 `finished`가 되면 앱이 `POST /api/v1/interviews/{id}/report`를 호출합니다. 내용 평가에 LLM을 쓰므로 몇 초 걸릴 수 있습니다.

```json
{
  "id": "…", "sessionId": "…",
  "verdict": "PASS", "verdictLabel": "찹쌀떡", "overallScore": 77,
  "summary": "총평", "strengths": ["…"], "improvements": ["…"],
  "nextGoal": "다음 면접에서는 결과를 수치로 말해 보기",
  "contentEvaluated": true,
  "questions": [
    { "questionId": "…", "number": 1, "depth": 0, "question": "자기소개를 해 주세요.", "answer": "STT 전사", "durationMs": 42000,
      "rating": "GOOD", "ratingLabel": "좋아요", "strength": "맡은 역할이 분명해요.", "improvement": "성과를 수치로 덧붙여 보세요." }
  ],
  "metrics": { "speech_rate_spm": { "value": 312.4, "unit": "spm" } },
  "createdAt": "…"
}
```

- `verdict`: `PASS`(찹쌀떡) 또는 `FAIL`(미역국). 종합 점수 60점 이상이면 `PASS`.
- 종합 점수 = 내용 60% + 말하기 25% + 태도 15%. 기기 지표가 없거나 내용 평가가 없으면 있는 항목의 비율로 다시 계산합니다.
- `contentEvaluated: false`는 `partial=true`로 만든 리포트라는 뜻입니다.
- `nextGoal`: 다음 면접에서 해 볼 한 가지 목표. 내용 평가가 없으면 `null`.
- `questions`: 답한 질문을 순서대로(꼬리질문 포함, `depth` 1~2). `rating`은 `GOOD`(좋아요) / `FAIR`(괜찮아요) / `NEEDS_WORK`(보완해봐요). 질문별 평가는 LLM이 준 것만 있고, 없거나 `partial=true`면 `rating`·`ratingLabel`·`strength`·`improvement`가 `null`입니다.

| 지표 | 단위 | 설명 |
|---|---|---|
| `speech_rate_spm` | spm | 분당 음절 수. 250~400이 무난(발화 5초 미만이면 없음) |
| `filler_count` / `filler_per_min` | 회 / 회·분 | 어, 음, 그러니까 같은 간투사 |
| `repetition_count` | 회 | 바로 이어진 같은 어절·어절 묶음 |
| `informal_count` | 회 | 반말 종결과 구어체 표현(진짜, 완전 등) |
| `posture_ratio` / `gaze_front_ratio` | 비율 | 기기에서 보낸 값의 평균. 보고가 없으면 없음 |
| `score_speech` / `score_nonverbal` / `score_content` | 점수 | 항목별 0~100점 |
| `ncs_communication` `ncs_problem_solving` `ncs_self_development` `ncs_interpersonal` `ncs_work_ethic` | 점수 | NCS 직업기초능력 5개 항목 |

없는 지표는 `metrics`에 키가 아예 없습니다. 이력 API(`GET /interviews`)의 `metrics`는 같은 키의 값만 담습니다.

## 데이터베이스 격리

같은 PostgreSQL 서버를 다른 서비스(library)와 공유하므로 다음 규칙을 따릅니다.

- 전용 롤 `chapssalddeok_app`, 전용 데이터베이스 `chapssalddeok` (`ops/db/setup.sql`, 관리자가 한 번 실행)
- 모든 테이블은 `chapssalddeok` 스키마 안에만 생성 (public 스키마 미사용). 마이그레이션 이력도 `chapssalddeok.schema_migrations`
- 앱은 시작 시 마이그레이션을 자동 실행합니다(`DATABASE_MIGRATE=false`로 끌 수 있음)
