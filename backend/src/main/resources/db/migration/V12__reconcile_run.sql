-- 결제 기록 대조를 마친 날짜. 멈춰 있던 동안 놓친 날짜를 깨어난 뒤에 찾는다
CREATE TABLE reconcile_run (
    target_date DATE        PRIMARY KEY,
    found       INT         NOT NULL,
    ran_at      TIMESTAMPTZ NOT NULL
);
