-- 전화 면접 예약. 알람과 통화 UI는 앱(AlarmManager + Foreground Service)이 맡고, 서버는 예약을 저장해 기기를 바꿔도 복원하게 한다.
CREATE TABLE chapssalddeok.phone_schedules (
    id VARCHAR(36) PRIMARY KEY,
    user_id VARCHAR(36) NOT NULL REFERENCES chapssalddeok.users (id) ON DELETE CASCADE,
    resume_id VARCHAR(36) REFERENCES chapssalddeok.resumes (id) ON DELETE SET NULL,
    job_role VARCHAR(100),
    scheduled_at TIMESTAMP WITH TIME ZONE NOT NULL,
    status VARCHAR(16) NOT NULL,
    session_id VARCHAR(36) REFERENCES chapssalddeok.interview_sessions (id) ON DELETE SET NULL,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL
);
CREATE INDEX idx_cs_phone_schedules_user ON chapssalddeok.phone_schedules (user_id, scheduled_at);
