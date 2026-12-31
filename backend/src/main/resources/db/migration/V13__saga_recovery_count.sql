-- 복구가 사가를 집은 횟수. 회원이 다시 시도한 횟수와 따로 센다
ALTER TABLE saga_instance
    ADD COLUMN recovery_count INT NOT NULL DEFAULT 0;
