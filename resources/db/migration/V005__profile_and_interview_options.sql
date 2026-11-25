-- 앱 마이페이지의 프로필, 이력서별 지원 직무, 면접 옵션(꼬리질문), 리포트의 질문별 피드백과 다음 목표.
ALTER TABLE chapssalddeok.users ADD COLUMN job_role VARCHAR(100);
ALTER TABLE chapssalddeok.users ADD COLUMN career_level VARCHAR(50);
ALTER TABLE chapssalddeok.users ADD COLUMN job_status VARCHAR(50);

ALTER TABLE chapssalddeok.resumes ADD COLUMN job_role VARCHAR(100);

ALTER TABLE chapssalddeok.interview_sessions ADD COLUMN follow_up BOOLEAN DEFAULT TRUE NOT NULL;

ALTER TABLE chapssalddeok.reports ADD COLUMN next_goal TEXT;
-- [{ "questionId", "rating", "strength", "improvement" }] JSON 배열.
ALTER TABLE chapssalddeok.reports ADD COLUMN question_feedback TEXT;
