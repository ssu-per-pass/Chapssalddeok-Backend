-- 무료 공급자 일 사용량 기록과 이력서 기반 질문 캐시.
CREATE TABLE chapssalddeok.ai_usage (
    usage_date DATE NOT NULL,
    provider VARCHAR(32) NOT NULL,
    unit VARCHAR(16) NOT NULL,
    amount BIGINT NOT NULL,
    PRIMARY KEY (usage_date, provider, unit)
);

CREATE TABLE chapssalddeok.question_bank (
    id VARCHAR(36) PRIMARY KEY,
    resume_id VARCHAR(36) NOT NULL REFERENCES chapssalddeok.resumes (id) ON DELETE CASCADE,
    job_role VARCHAR(100) NOT NULL,
    seq INTEGER NOT NULL,
    text TEXT NOT NULL,
    UNIQUE (resume_id, job_role, seq)
);
