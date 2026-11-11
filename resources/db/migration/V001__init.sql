-- 찹쌀떡 전용 스키마. 같은 PostgreSQL 서버의 다른 서비스(library 등)와 이름이 겹치지 않도록
-- 모든 객체를 chapssalddeok 스키마 안에 만든다. public 스키마는 사용하지 않는다.
CREATE SCHEMA IF NOT EXISTS chapssalddeok;

CREATE TABLE chapssalddeok.users (
    id VARCHAR(36) PRIMARY KEY,
    firebase_uid VARCHAR(128) NOT NULL UNIQUE,
    email VARCHAR(320),
    display_name VARCHAR(200),
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL
);

CREATE TABLE chapssalddeok.resumes (
    id VARCHAR(36) PRIMARY KEY,
    user_id VARCHAR(36) NOT NULL REFERENCES chapssalddeok.users (id) ON DELETE CASCADE,
    file_name VARCHAR(255) NOT NULL,
    extracted_text TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL
);
CREATE INDEX idx_cs_resumes_user ON chapssalddeok.resumes (user_id);

CREATE TABLE chapssalddeok.interview_sessions (
    id VARCHAR(36) PRIMARY KEY,
    user_id VARCHAR(36) NOT NULL REFERENCES chapssalddeok.users (id) ON DELETE CASCADE,
    resume_id VARCHAR(36) REFERENCES chapssalddeok.resumes (id) ON DELETE SET NULL,
    job_role VARCHAR(100),
    mode VARCHAR(16) DEFAULT 'MOCK' NOT NULL,
    status VARCHAR(32) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL,
    finished_at TIMESTAMP WITH TIME ZONE
);
CREATE INDEX idx_cs_sessions_user ON chapssalddeok.interview_sessions (user_id, created_at);

CREATE TABLE chapssalddeok.questions (
    id VARCHAR(36) PRIMARY KEY,
    session_id VARCHAR(36) NOT NULL REFERENCES chapssalddeok.interview_sessions (id) ON DELETE CASCADE,
    seq INTEGER NOT NULL,
    follow_up_depth INTEGER DEFAULT 0 NOT NULL,
    parent_question_id VARCHAR(36) REFERENCES chapssalddeok.questions (id) ON DELETE CASCADE,
    text TEXT NOT NULL,
    UNIQUE (session_id, seq)
);

CREATE TABLE chapssalddeok.answers (
    id VARCHAR(36) PRIMARY KEY,
    question_id VARCHAR(36) NOT NULL UNIQUE REFERENCES chapssalddeok.questions (id) ON DELETE CASCADE,
    transcript TEXT NOT NULL,
    duration_ms INTEGER,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL
);

CREATE TABLE chapssalddeok.reports (
    id VARCHAR(36) PRIMARY KEY,
    session_id VARCHAR(36) NOT NULL UNIQUE REFERENCES chapssalddeok.interview_sessions (id) ON DELETE CASCADE,
    verdict VARCHAR(16) NOT NULL,
    summary TEXT,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL
);

CREATE TABLE chapssalddeok.report_metrics (
    id VARCHAR(36) PRIMARY KEY,
    report_id VARCHAR(36) NOT NULL REFERENCES chapssalddeok.reports (id) ON DELETE CASCADE,
    metric VARCHAR(32) NOT NULL,
    metric_value DOUBLE PRECISION NOT NULL,
    unit VARCHAR(16),
    UNIQUE (report_id, metric)
);
