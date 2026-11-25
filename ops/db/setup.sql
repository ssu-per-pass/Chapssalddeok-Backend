-- 관리자(postgres)가 원격 PostgreSQL에서 한 번 실행한다. 앱은 이 스크립트를 실행하지 않는다.
-- 같은 서버의 library 서비스와 분리하기 위해 전용 롤·전용 데이터베이스를 만든다.
--   psql -U postgres -v app_password="'<비밀번호>'" -f ops/db/setup.sql
CREATE ROLE chapssalddeok_app LOGIN PASSWORD :app_password;
CREATE DATABASE chapssalddeok OWNER chapssalddeok_app;
REVOKE CONNECT ON DATABASE chapssalddeok FROM PUBLIC;
GRANT CONNECT ON DATABASE chapssalddeok TO chapssalddeok_app;
-- 앱 연결: DATABASE_URL=jdbc:postgresql://localhost:5432/chapssalddeok  DATABASE_USER=chapssalddeok_app
-- 테이블은 마이그레이션이 chapssalddeok 스키마 안에 만든다.
