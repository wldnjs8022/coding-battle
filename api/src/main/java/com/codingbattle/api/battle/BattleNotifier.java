package com.codingbattle.api.battle;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 대결 소식을 STOMP로 보낸다. 바로 보내지 않고, 지금 트랜잭션이 커밋된 "뒤에" 보낸다.
 *
 * <p>왜 커밋한 뒤인가: 소식은 DB에 쓴 변화(대결 시작, 제출, 종료)를 알리는 것이다. 트랜잭션 안에서 바로 보내면 그 뒤에
 * 트랜잭션이 롤백됐을 때 일어나지 않은 일을 알린 셈이 된다(예: 롤백된 종료). 커밋한 뒤에 보내면 그런 일이 없다. 대신 커밋과
 * 보내기 사이에 서버가 죽으면 소식이 빠지는데, 브라우저는 다시 연결할 때 GET으로 화면을 맞추므로 괜찮다. 채점 요청처럼
 * 빠지면 안 되는 메시지는 아웃박스를 쓰지만, 화면 알림은 놓쳐도 다시 맞출 수 있어서 이렇게 가볍게 보낸다.
 *
 * <p>한 트랜잭션에서 여러 소식을 걸어 두면 건 순서대로 나간다(트랜잭션 동기화는 등록한 순서대로 불린다).
 */
@Component
public class BattleNotifier {

    private static final Logger log = LoggerFactory.getLogger(BattleNotifier.class);

    /** 낸 사람에게만 가는 채점 결과의 주소. 브라우저는 /user/queue/submissions를 구독한다. */
    static final String SUBMISSIONS_QUEUE = "/queue/submissions";

    private final SimpMessagingTemplate messagingTemplate;

    public BattleNotifier(SimpMessagingTemplate messagingTemplate) {
        this.messagingTemplate = messagingTemplate;
    }

    /** 대결의 토픽(/topic/battles/{id})을 구독한 사람 모두에게 보낸다. 참가자만 구독할 수 있다. */
    void toBattle(BattleMessage message) {
        String destination = topicOf(message.battleId());
        afterCommit(() -> messagingTemplate.convertAndSend(destination, message), message);
    }

    /**
     * userId에게만 보낸다. 받는 쪽은 /user/queue/submissions를 구독한다. Spring이 그 사용자의 연결마다 따로 있는 큐로 바꿔
     * 보내므로, 같은 주소를 구독한 다른 사람은 받지 못한다.
     */
    void toUser(long userId, BattleMessage message) {
        afterCommit(() -> messagingTemplate.convertAndSendToUser(String.valueOf(userId), SUBMISSIONS_QUEUE, message),
                message);
    }

    static String topicOf(long battleId) {
        return "/topic/battles/" + battleId;
    }

    private static void afterCommit(Runnable send, BattleMessage message) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            // 대결을 바꾸는 곳은 모두 트랜잭션 안이다. 밖에서 불렀다면 "커밋한 뒤"가 없으므로 코드의 실수다.
            throw new IllegalStateException("Battle messages must be sent from inside a transaction: " + message);
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    send.run();
                } catch (RuntimeException e) {
                    // 이미 커밋했으므로 예외를 던져도 되돌릴 것이 없다. 던지면 요청이 실패로 보이거나 큐의 메시지가 다시
                    // 배달될 뿐이다. 남기고 넘어간다. 브라우저는 다시 연결하면 GET으로 맞춘다.
                    log.warn("Could not send battle message {}", message, e);
                }
            }
        });
    }
}
