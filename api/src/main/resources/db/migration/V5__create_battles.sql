-- 3단계: 1:1 대결. 방(battles), 방의 두 사람(battle_participants), 대결에서 낸 제출(submissions.battle_id).
--
-- 대결의 상태는 WAITING(방에서 기다림) → IN_PROGRESS(진행 중) → FINISHING(시간이 끝났고 채점 중인 제출을 기다림) → FINISHED
-- 순서로만 바뀐다. 시작하기 전에 누가 나가면 WAITING → CANCELLED가 된다. 상태를 바꾸는 UPDATE는 모두 "기대한 상태일 때만"
-- 바꾸는 조건부 UPDATE다(battle.BattleRepository). 대결을 끝내는 UPDATE에서 1행을 바꾼 트랜잭션만 종료 소식을 보낸다.
CREATE TABLE battles
(
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
    -- 상대에게 알려 주는 6자리 초대 코드. 헷갈리는 글자(0, O, 1, I)를 뺀 대문자와 숫자 32가지에서 고른다(battle.InviteCodes).
    -- 같은 코드가 이미 있으면 UNIQUE 키에 걸리므로 새 코드로 다시 넣는다.
    invite_code    CHAR(6)     NOT NULL,
    problem_id     BIGINT      NOT NULL,
    status         VARCHAR(16) NOT NULL,
    created_at     DATETIME(6) NOT NULL,
    -- 둘 다 준비하면 정한다. starts_at = 그때 + 카운트다운(5초), ends_at = starts_at + 대결 시간(30분). 그전에는 비어 있다.
    starts_at      DATETIME(6) NULL,
    ends_at        DATETIME(6) NULL,
    -- FINISHED나 CANCELLED가 된 시각. 그전에는 비어 있다.
    finished_at    DATETIME(6) NULL,
    -- 이긴 사람. 무승부이거나 취소됐거나 아직 끝나지 않았으면 비어 있다.
    winner_user_id BIGINT      NULL,
    -- 끝난 이유(battle.FinishReason의 이름). 아직 끝나지 않았으면 비어 있다.
    finish_reason  VARCHAR(32) NULL,
    UNIQUE KEY uk_battles_invite_code (invite_code),
    -- 1초마다 도는 스케줄러가 "진행 중(IN_PROGRESS)이거나 결과를 기다리는(FINISHING) 대결"을 이 인덱스로 찾는다. 끝난 대결이
    -- 아무리 쌓여도 그 둘만 읽는다.
    KEY idx_battles_status (status),
    CONSTRAINT fk_battles_problem FOREIGN KEY (problem_id) REFERENCES problems (id),
    CONSTRAINT fk_battles_winner FOREIGN KEY (winner_user_id) REFERENCES users (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci;

-- 대결의 참가자. 방을 만든 사람(host)과 초대 코드로 들어온 사람, 많아야 두 명이다.
--
-- wrong_count, solved_at, solved_submission_id, score_seconds는 이 사람의 대결 제출에서 계산한 성적을 저장해 둔 것이다.
-- 채점 결과가 반영될 때마다 제출을 오래된 것부터 다시 훑어 바뀐 값만 고쳐 쓴다(battle.BattleScoring). 결과는 순서가 뒤바뀌어
-- 올 수 있어서, 앞선 제출이 아직 채점 중이면 그 뒤의 결과는 아직 세지 않는다. 그래서 채점 중인 제출이 있는 동안
-- wrong_count는 "지금까지 확실히 틀린 수"이고 더 늘 수 있다.
CREATE TABLE battle_participants
(
    battle_id            BIGINT      NOT NULL,
    user_id              BIGINT      NOT NULL,
    -- 방을 만든 사람이면 TRUE
    host                 BOOLEAN     NOT NULL,
    ready                BOOLEAN     NOT NULL,
    joined_at            DATETIME(6) NOT NULL,
    -- 점수에 들어가는 정답 제출보다 먼저 낸 틀린 제출(WA, TLE, MLE, RE) 수. CE와 SYSTEM_ERROR는 세지 않는다.
    wrong_count          INT         NOT NULL,
    -- 힌트를 연 시각. 열지 않았으면 비어 있다. 힌트를 몇 개 열었는지만 세지 않고 시각을 남기는 것은 "정답 제출보다 먼저 연
    -- 힌트만 벌점에 넣는다"는 규칙 때문이다. 정답을 제출한 뒤 채점을 기다리는 동안 연 힌트는 그 정답의 점수에 넣지 않는다.
    hint1_opened_at      DATETIME(6) NULL,
    hint2_opened_at      DATETIME(6) NULL,
    -- 점수에 들어간 정답 제출의 제출 시각과 id. 아직 맞히지 못했으면 비어 있다. 한 번 채워지면 바뀌지 않는다.
    solved_at            DATETIME(6) NULL,
    solved_submission_id BIGINT      NULL,
    -- 점수(초). 낮을수록 좋다. (solved_at - 시작 시각)의 초 + 틀린 수 × 벌점 + solved_at까지 연 힌트의 벌점. 맞히기 전에는 비어 있다.
    score_seconds        INT         NULL,
    PRIMARY KEY (battle_id, user_id),
    -- "이 사람이 들어가 있는, 끝나지 않은 대결이 있는가"(한 사람은 그런 대결에 하나만 들어갈 수 있다)를 이 인덱스로 찾는다.
    KEY idx_battle_participants_user (user_id),
    CONSTRAINT fk_battle_participants_battle FOREIGN KEY (battle_id) REFERENCES battles (id),
    CONSTRAINT fk_battle_participants_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_battle_participants_solved_submission FOREIGN KEY (solved_submission_id) REFERENCES submissions (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci;

-- 대결에서 낸 제출이면 그 대결. 비어 있으면 연습 제출이다. 대결 제출도 연습 제출과 똑같이 아웃박스와 큐를 거쳐 채점된다.
--
-- 인덱스는 "이 대결에서 이 사람이 낸 제출, 오래된 것부터"를 찾고 정렬까지 끝낸다. 점수를 매길 때 제출을 이 순서로 훑는다.
-- InnoDB의 보조 인덱스는 끝에 기본 키(id)를 달고 있어서 ORDER BY submitted_at, id도 따로 정렬하지 않는다.
-- 연습 제출 목록(내가 이 문제에 낸 제출)은 그대로 V3의 인덱스로 찾고, 행마다 battle_id가 비었는지 확인해 대결 제출을 뺀다.
ALTER TABLE submissions
    ADD COLUMN battle_id BIGINT NULL AFTER problem_id,
    ADD KEY idx_submissions_battle_user_submitted (battle_id, user_id, submitted_at),
    ADD CONSTRAINT fk_submissions_battle FOREIGN KEY (battle_id) REFERENCES battles (id);

-- 문제의 힌트. problems/{slug}/hints.md의 "## " 제목마다 하나인 힌트 중 앞의 두 개다(대결은 힌트를 2단계까지만 쓴다).
-- 제목, 본문처럼 api가 시작할 때 ProblemSyncService가 폴더 내용으로 맞춘다. 힌트가 그보다 적으면 남는 열은 비어 있다.
-- 이 마이그레이션 직후에는 기존 문제의 힌트가 비어 있다가, api가 뜰 때 폴더에서 읽어 채운다.
ALTER TABLE problems
    ADD COLUMN hint1_md MEDIUMTEXT NULL,
    ADD COLUMN hint2_md MEDIUMTEXT NULL;
