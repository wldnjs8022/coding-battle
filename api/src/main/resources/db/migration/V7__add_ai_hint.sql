-- 5단계: AI 힌트. 대결에서 글로 쓴 힌트(1, 2단계)를 모두 연 사람은 AI(Claude)에게 힌트를 한 번 더 받을 수 있다(3단계).
--
-- AI는 몇 초씩 걸려서, 대결 행을 잠근 트랜잭션 안에서 부르지 않는다(battle.AiHintService). 요청을 받으면 짧은 트랜잭션에서
-- "받는 중"이라고 적어 두고 커밋한 뒤 AI를 부르고, 답이 오면 다른 짧은 트랜잭션에서 힌트를 적는다. 그래서 열이 셋이다.
--
-- ai_hint_requested_at: 받는 중인 요청이 시작한 시각. 받는 중이 아니면 비어 있다. 같은 사람이 두 번 누르면 이 값을 보고
--   두 번째 요청을 거절한다. 답을 적거나 실패하면 비운다. api가 AI를 기다리다 죽으면 비우지 못하고 남는데, 이 시각이
--   AI 제한 시간 + 30초보다 오래됐으면 다음 요청이 덮어쓴다. 판정(점수, 종료 조건)에는 쓰지 않는다.
-- ai_hint_opened_at: AI 힌트를 연 시각. 요청한 때가 아니라 답을 받아 적은 때다. 1, 2단계처럼 정답 제출보다 먼저 연 것만
--   벌점에 넣는다(battle.BattleScoring). 그래서 정답을 낸 뒤에 받은 AI 힌트는 벌점이 없다. 그 정답에 도움이 될 수 없었으니까.
-- ai_hint_md: AI가 준 힌트(마크다운). 연 사람에게만 보여 준다. 1, 2단계의 글은 문제(problems.hint1_md, hint2_md)에 있지만,
--   AI 힌트는 사람마다 다르므로 참가자 행에 둔다.
ALTER TABLE battle_participants
    ADD COLUMN ai_hint_requested_at DATETIME(6) NULL AFTER hint2_opened_at,
    ADD COLUMN ai_hint_opened_at    DATETIME(6) NULL AFTER ai_hint_requested_at,
    ADD COLUMN ai_hint_md           MEDIUMTEXT  NULL AFTER ai_hint_opened_at;
