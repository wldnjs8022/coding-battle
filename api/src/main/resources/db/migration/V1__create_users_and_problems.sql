-- utf8mb4_0900_ai_ci는 대소문자를 가리지 않는다. 그래서 UNIQUE 키에서 'Jiwon'과 'jiwon'은 같은 닉네임이다.
CREATE TABLE users
(
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    nickname   VARCHAR(20) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    UNIQUE KEY uk_users_nickname (nickname)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci;

-- problems/{slug}/ 폴더의 사본. 애플리케이션이 시작할 때 ProblemSyncService가 폴더 내용으로 맞춘다.
CREATE TABLE problems
(
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    slug          VARCHAR(64)  NOT NULL,
    title         VARCHAR(100) NOT NULL,
    statement_md  MEDIUMTEXT   NOT NULL,
    time_limit_ms INT          NOT NULL,
    memory_mb     INT          NOT NULL,
    testset_hash  CHAR(64)     NOT NULL,
    created_at    DATETIME(6)  NOT NULL,
    updated_at    DATETIME(6)  NOT NULL,
    UNIQUE KEY uk_problems_slug (slug)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci;
