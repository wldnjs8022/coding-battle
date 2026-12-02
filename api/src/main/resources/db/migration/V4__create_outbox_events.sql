-- 아웃박스(transactional outbox). api가 RabbitMQ로 보낼 메시지를 바로 보내지 않고 먼저 이 테이블에 적는다.
--
-- DB 트랜잭션과 RabbitMQ 전송은 하나로 묶을 수 없다. 제출을 저장하는 트랜잭션 안에서 채점 요청을 바로 보내면, 보낸 뒤에
-- 커밋이 실패했을 때 없는 제출을 채점하라는 요청이 나간다. 커밋한 뒤에 보내면, 그 사이에 서버가 죽었을 때 제출은 저장됐는데
-- 채점 요청은 영영 나가지 않는다. 그래서 채점 요청을 제출과 같은 트랜잭션으로 이 테이블에 넣는다. 둘은 함께 커밋되거나 함께
-- 롤백된다. 실제로 보내는 일은 아웃박스 릴레이(OutboxRelay)가 따로 한다. 아직 보내지 않은 행을 0.5초마다 읽어 보내고,
-- RabbitMQ가 받았다고 확인(publisher confirm)해 준 행에만 sent_at을 채운다.
--
-- 보낸 행도 지우지 않는다. 무엇이 언제 나갔는지 들여다볼 수 있게 남겨 둔다(오래 운영하는 서비스라면 주기적으로 지운다).
CREATE TABLE outbox_events
(
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    -- 이 메시지가 가리키는 것의 id. type이 JUDGE_REQUESTED면 제출(submissions)의 id다.
    aggregate_id BIGINT      NOT NULL,
    -- 메시지 종류(OutboxEventType의 이름). 릴레이가 이것을 보고 어느 큐로 보낼지 정한다.
    type         VARCHAR(64) NOT NULL,
    -- 보낼 메시지 본문. 릴레이는 읽은 값을 바꾸지 않고 그대로 보낸다. MySQL은 JSON 열을 정리해서 저장하므로 읽어 오면
    -- 키 순서와 공백이 넣을 때와 다를 수 있다. 내용(키와 값)은 같다.
    payload      JSON        NOT NULL,
    created_at   DATETIME(6) NOT NULL,
    -- RabbitMQ가 받았다고 확인한 시각. NULL이면 아직 보내지 못했다.
    sent_at      DATETIME(6) NULL,
    -- 릴레이의 "WHERE sent_at IS NULL ORDER BY id LIMIT 100"을 이 인덱스로 찾는다. 인덱스 안에서 sent_at이 NULL인 행들이
    -- 한데 모여 id 순서로 놓여 있으므로, 보낸 행이 아무리 쌓여도 안 보낸 행만 앞에서부터 읽고 따로 정렬하지 않는다.
    KEY idx_outbox_events_unsent (sent_at, id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci;
