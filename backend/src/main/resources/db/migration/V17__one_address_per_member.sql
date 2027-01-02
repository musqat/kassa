-- 회원당 기본 배송지 하나. 기본이 아닌 옛 배송지와 탈퇴한 회원의 배송지는 삭제
DELETE FROM address a
WHERE NOT a.is_default
   OR EXISTS (SELECT 1 FROM address b WHERE b.user_id = a.user_id AND b.is_default AND b.id > a.id)
   OR EXISTS (SELECT 1 FROM users u WHERE u.id = a.user_id AND u.deleted_at IS NOT NULL);

DROP INDEX ix_address_user;

ALTER TABLE address
    DROP COLUMN is_default,
    ADD CONSTRAINT uk_address_user UNIQUE (user_id);
