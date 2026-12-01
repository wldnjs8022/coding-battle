-- 연습 제출. 상태는 PENDING(채점 대기) → JUDGING(채점 중) → DONE(끝) 순서로 바뀐다. 채점을 시작하지 못한 제출은
-- PENDING에서 바로 DONE이 된다. verdict, time_ms, judged_at은 DONE이 될 때 함께 채우고, 그전에는 비어 있다.
CREATE TABLE submissions
(
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id      BIGINT      NOT NULL,
    problem_id   BIGINT      NOT NULL,
    language     VARCHAR(16) NOT NULL,
    code         MEDIUMTEXT  NOT NULL,
    status       VARCHAR(16) NOT NULL,
    verdict      VARCHAR(16) NULL,
    failed_case  VARCHAR(8)  NULL,
    time_ms      INT         NULL,
    message      TEXT        NULL,
    submitted_at DATETIME(6) NOT NULL,
    judged_at    DATETIME(6) NULL,
    -- "내가 이 문제에 낸 제출, 최근 것부터"를 이 인덱스 하나로 찾고 정렬까지 끝낸다. InnoDB의 보조 인덱스는 끝에 기본 키(id)를
    -- 달고 있어서, ORDER BY submitted_at DESC, id DESC도 따로 정렬하지 않고 인덱스를 거꾸로 읽으면 된다.
    KEY idx_submissions_user_problem_submitted (user_id, problem_id, submitted_at),
    -- 외래 키 열에는 인덱스가 있어야 한다. user_id는 위 인덱스의 맨 앞 열이라 그것을 쓰고, problem_id에는 MySQL이
    -- 제약 이름(fk_submissions_problem)으로 인덱스를 저절로 만든다.
    CONSTRAINT fk_submissions_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_submissions_problem FOREIGN KEY (problem_id) REFERENCES problems (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci;
