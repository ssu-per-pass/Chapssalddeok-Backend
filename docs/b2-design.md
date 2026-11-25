# B2 설계: AI 연동과 모의 면접 루프

범위: STT·LLM 연동, 무료 한도 분배, 면접 세션 흐름(WebSocket). 리포트 계산(지표·NCS 평가)은 B3입니다.

## 1. 공급자 분배

| 작업(`AiTask`) | 1순위 | 대체 | 비고 |
|---|---|---|---|
| `TRANSCRIBE` 답변 STT | Groq `whisper-large-v3-turbo` | 없음(B2 범위 밖) | 한도 28,800초/일(확인 필요) |
| `FOLLOW_UP` 꼬리질문 | Groq `gpt-oss-20b` | Groq `gpt-oss-120b` → EXAONE | 짧은 입출력, 지연 중요 |
| `QUESTION_GEN` 기본 질문 | EXAONE `k-exaone_v2.5` | Groq `gpt-oss-20b`(이력서 요약본) | 결과를 DB에 저장해 재사용 |
| `EVALUATION` 평가(B3) | EXAONE | Groq `gpt-oss-120b` | 긴 문맥 |

- 작업별 순서는 설정 한 곳(`AiRoutes`)에서만 정합니다. 한도가 바뀌면 이 설정만 바꿉니다.
- EXAONE은 OpenAI 호환 API라서 Groq 채팅과 같은 클라이언트 구현을 재사용합니다(`baseUrl`, `model`, `apiKey`만 다름).
- `EXAONE_ENABLED=false`면 이력서 원문이 EXAONE으로 나가지 않도록 `QUESTION_GEN`이 Groq 요약본 경로로만 갑니다. EXAONE은 입출력이 학습에 쓰일 수 있어서(약관 2.3) 학습 거부를 켠 뒤에만 켭니다.

## 2. 구성 요소

```
domain/ai
  LlmProvider      suspend chat(messages, maxTokens, json=false): LlmResult(text, usage)
  SttProvider      suspend transcribe(wav, hint): SttResult(text, audioSeconds)
  AiRouter         작업별 순서대로 시도, 한도·429·장애 시 다음 공급자로
  QuotaGuard       reserve(provider, unit, amount): Boolean / record(...)
data/ai
  OpenAiCompatibleLlm   Ktor Client. Groq·EXAONE 공용
  GroqWhisperStt        multipart /audio/transcriptions
  ProviderRateLimiter   공급자별 최소 간격·동시 1개, Retry-After·x-*-rate-limit 반영
  ExposedUsageLedger    일별 사용량 기록 (V002 ai_usage)
domain/interview
  InterviewFlow    질문 순서·꼬리질문 결정(상태 기계)
transport
  InterviewSocket  WebSocket 이벤트 처리
```

- Ktor Client(CIO)와 클라이언트용 ContentNegotiation을 의존성에 추가합니다.
- 키는 서버 환경변수만 사용합니다: `GROQ_API_KEY`, `EXAONE_API_KEY`. 로그에 키·프롬프트·전사 텍스트를 남기지 않습니다.
- 자동 테스트는 가짜 `LlmProvider`/`SttProvider`와 Ktor `MockEngine`만 사용합니다. 실제 API 호출은 수동 스모크 테스트로 분리합니다.

## 3. 한도 관리

- **EXAONE**: 초당 1회로 가정해 요청을 한 줄로 세웁니다. 429면 `retry-after`(없으면 1초) 뒤 최대 2회 재시도하고, 그래도 실패하면 대체 공급자로 넘어갑니다.
- **Groq**: 요청 전에 토큰을 추정합니다(한글은 글자당 약 1.5토큰으로 보수적으로 계산). 분당 8K를 넘길 입력은 보내기 전에 잘라 냅니다. 응답 헤더의 사용량으로 실제값을 기록합니다.
- **일 예산**: `QuotaGuard`가 UTC 날짜 기준으로 토큰·오디오 초를 합산하고, 설정한 비율(`AI_DEMO_RESERVE`, 기본 30%)은 평소에 쓰지 못하게 막습니다. 데모 당일에만 `AI_DEMO_MODE=true`로 해제합니다.
- 한도에 막히면 면접을 끊지 않고 저하 모드로 갑니다: 꼬리질문을 생략하고 다음 기본 질문으로 넘어갑니다.
- 질문은 이력서·직무 단위로 캐시합니다(V002 `question_bank`). 같은 조합의 다음 면접은 LLM 호출 없이 시작합니다.

## 4. 데이터(V002)

- `ai_usage(day, provider, unit, amount)` — `(day, provider, unit)` 유일. `unit`은 `tokens`/`audio_seconds`/`requests`
- `question_bank(id, resume_id, job_role, seq, text)` — 이력서 삭제 시 함께 삭제
- `interview_sessions`: `resume_id`, `job_role`, `mode`(`MOCK`/`PHONE`)는 V001에 이미 있음. 생성 API가 채우도록 확장
- `questions`, `answers`: V001 테이블을 그대로 사용(전사 텍스트·길이 저장, 오디오 원본은 저장하지 않음)

## 5. 면접 흐름

세션 상태: `created` → `in_progress` → `finished`.

1. `POST /api/v1/interviews` `{ resumeId, jobRole, mode }` — 소유한 이력서인지 검증. 기본 질문 5개를 확보(캐시 → 없으면 `QUESTION_GEN`)하고 `questions`에 저장.
2. 앱이 `GET /ws/interviews/{id}`에 연결(Bearer). 서버가 현재 질문을 보냅니다. 재연결하면 현재 상태를 다시 보내 이어 갑니다.
3. 답변: 앱이 `answer.start` → 오디오 바이너리 프레임 → `answer.end`.
4. 서버가 WAV로 감싸 STT → `transcript` 전송 → `answers` 저장.
5. `FOLLOW_UP`: 깊이 < 2이면 꼬리질문이 필요한지 판단합니다. 1.5초 안에 못 끝나면 `filler`(고정 멘트 몇 개 중 하나)를 먼저 보냅니다. 필요 없으면 다음 기본 질문으로 갑니다.
6. 마지막 질문이 끝나면 `finished`를 보내고 세션을 닫습니다. 리포트는 B3입니다.

### 오디오 규약
- 앱은 **16kHz·모노·16bit PCM 원시 데이터**를 약 20~40KB 단위의 바이너리 프레임으로 보냅니다. WAV 헤더는 서버가 붙입니다.
- 답변 1회 최대 120초(약 3.8MB). 초과하면 서버가 `error { code: "answer_too_long" }`를 보내고 거기까지만 처리합니다.
- STT 힌트 프롬프트에 간투사("어", "음", "그") 포함 예시를 넣어, 말버릇이 전사에서 지워지는 것을 줄입니다(B3 지표의 원료).

### 이벤트 (JSON 텍스트 프레임)
서버 → 앱: `question`, `filler`, `transcript`, `degraded { reason }`, `finished`, `error { code, message }`
앱 → 서버: `answer.start { questionId }`, `answer.end { questionId, durationMs }`, `metrics { questionId, posture, gazeFrontRatio }`, `finish`

`metrics`는 B3에서 리포트에 합칩니다. B2에서는 수신해 저장만 합니다.

## 6. 보호 장치
- 서버 전체 동시 면접 세션 2개까지, 사용자당 1개(초과 시 `session_busy`). 저사양 VM과 무료 한도 보호용입니다.
- 소켓은 무음·무응답 5분이면 닫습니다. 텍스트 프레임은 16KB, 바이너리 프레임은 64KB 상한.
- LLM의 JSON 응답은 스키마를 검증하고, 실패하면 한 번만 재요청한 뒤 저하 모드로 갑니다.

## 7. 구현 순서와 커밋 단위
1. AI 포트·`AiRouter`·가짜 구현과 테스트
2. 공급자별 속도 제한기와 `QuotaGuard`, V002 `ai_usage`
3. OpenAI 호환 LLM 클라이언트(Groq·EXAONE) — `MockEngine` 테스트(429, 재시도, JSON 검증)
4. Groq Whisper 클라이언트
5. `question_bank`와 기본 질문 생성, 세션 생성 API 확장
6. `InterviewFlow`와 WebSocket 이벤트 처리
7. `docs/api.md` 갱신

## 구현과 설계의 차이
- 공급자 이름(한도 기록 키)은 `groq`(gpt-oss-20b), `groq-120b`, `groq-stt`, `exaone`입니다.
- 질문 순서는 `questions.seq`로 표현합니다(기본 질문 10, 20, …, 꼬리질문은 부모 seq + 1). `depth` 컬럼은 예약어 충돌을 피해 `follow_up_depth`로 만들었습니다.
- `metrics` 이벤트는 B3부터 질문별로 저장해 리포트에 반영합니다([b3-design.md](b3-design.md)).
- 면접 생성 API는 본문이 없으면 빈 세션을 만들던 기존 동작을 유지합니다.
- 키 설정과 배포는 [ops.md](ops.md)에 정리했습니다.

## 확인이 필요한 항목
- Groq 무료 한도는 사용자가 콘솔에서 확인했다: 분당 30요청, 일 1K요청, 분당 8K토큰, 일 200K토큰(LLM). Whisper 한도는 아직 미확인
- EXAONE 학습 거부 설정 방법·기본값, 키 만료(발급 후 30일) 재발급 일정
- EXAONE 초당 1회 한도의 공식 확인(현재는 사용자 보고뿐)
