-- 리포트 상세와 기기에서 측정한 질문별 지표.
ALTER TABLE chapssalddeok.reports ADD COLUMN overall_score INTEGER;
ALTER TABLE chapssalddeok.reports ADD COLUMN strengths TEXT;
ALTER TABLE chapssalddeok.reports ADD COLUMN improvements TEXT;

CREATE TABLE chapssalddeok.question_metrics (
    question_id VARCHAR(36) PRIMARY KEY REFERENCES chapssalddeok.questions (id) ON DELETE CASCADE,
    posture DOUBLE PRECISION,
    gaze_front_ratio DOUBLE PRECISION
);
