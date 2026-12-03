-- 4단계: 대결 행의 버전. 대결을 끝내는 방법 셋(비관적 락, 조건부 UPDATE, 낙관적 락)을 견주려고 더한다.
--
-- 낙관적 락(app.battle.finish-strategy: OPTIMISTIC)은 잠그지 않고 대결을 version과 함께 읽어 끝낼지 정한 뒤,
-- "UPDATE battles SET ..., version = version + 1 WHERE id = ? AND version = 읽은 값"으로 쓴다. 그사이 누가 대결을 바꿨으면 version이
-- 달라져 0행이 되고, 다시 읽어 다시 정한다.
--
-- 그래서 대결에 딸린 것을 바꾸는 쪽은 모두 version을 1 올린다(battle.BattleRepository의 "버전 규칙"). 대결 행을 바꾸는 문장은
-- 모두 같은 문장에서 올리고, 대결 제출을 넣거나 힌트를 적거나 참가자의 성적을 고쳐 적는 트랜잭션은 같은 트랜잭션에서 올린다.
-- 하나라도 빠뜨리면 낙관적 락은 그 변화를 못 본 채 쓴다. 예를 들어 종료 직전에 들어온 제출이 버전을 올리지 않으면, 그 제출을
-- 못 보고 "채점 중인 제출이 없다"고 정한 시간 종료(TIME_UP)가 그대로 써진다.
--
-- 비관적 락과 조건부 UPDATE는 이 열로 쓸지 말지를 정하지 않지만 버전은 똑같이 올린다. 한 api 안에서 방법을 바꿔 가며 견주는
-- 테스트에서 서로 다른 방법이 같은 대결을 함께 만질 수 있어서다. 이미 있는 대결은 0에서 시작한다.
ALTER TABLE battles
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0 AFTER finish_reason;
