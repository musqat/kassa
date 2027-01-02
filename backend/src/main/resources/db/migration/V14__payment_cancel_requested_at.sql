-- 결제 취소를 시작한 시각. 끝나지 않은 취소를 찾는 용도
ALTER TABLE payment
    ADD COLUMN cancel_requested_at TIMESTAMPTZ;

-- 이미 취소를 시작한 결제는 승인 시각으로 채움
UPDATE payment
SET cancel_requested_at = COALESCE(approved_at, requested_at)
WHERE cancel_idempotency_key IS NOT NULL;
