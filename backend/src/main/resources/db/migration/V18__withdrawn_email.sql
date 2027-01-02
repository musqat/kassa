-- 탈퇴한 회원의 이메일 자리를 이메일 형식이 아닌 값으로 변경
UPDATE users SET email = login_id WHERE deleted_at IS NOT NULL;
