-- 사가 실행 임대. 같은 주문의 사가는 임대를 잡은 실행 하나만 진행
ALTER TABLE saga_instance
    ADD COLUMN lease_token VARCHAR(36),
    ADD COLUMN lease_until TIMESTAMPTZ;
