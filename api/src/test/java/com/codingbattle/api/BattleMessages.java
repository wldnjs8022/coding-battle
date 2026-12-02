package com.codingbattle.api;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 서버가 보낸 대결 소식을 모두 기록한다. 브로커 채널(brokerChannel)에 붙는 인터셉터라서, 구독한 브라우저가 있든 없든 서버가
 * 무엇을 몇 번 보냈는지 셀 수 있다. "종료 소식은 한 번만", "롤백된 변경은 알리지 않는다"를 여기서 확인한다. 브라우저가 실제로
 * 받는지는 STOMP 클라이언트로 따로 본다(battle.BattleStompTest).
 *
 * <p>서버가 소식을 보내면 브로커 채널에는 보낸 주소 그대로(/topic/battles/{id}, /user/{사용자 id}/queue/submissions) 한 번
 * 지나간다. 사용자 주소는 그 뒤 Spring이 연결마다의 큐(/queue/submissions-user...)로 바꿔 한 번 더 보내는데, 그것은 세지 않는다.
 *
 * <p>소식마다 보낸 스레드의 이름도 남긴다. 인터셉터(preSend)는 보낸 쪽의 스레드에서 불리고, 대결 소식은 트랜잭션이 커밋된
 * 뒤 그 트랜잭션의 스레드에서 나간다(battle.BattleNotifier). 그래서 스레드 이름으로 어느 쪽이 대결을 바꿨는지 알 수 있다.
 * 1초마다 도는 스케줄러는 이름이 scheduling-으로 시작하는 스레드에서 돈다(config.SchedulingConfig).
 */
public class BattleMessages implements ChannelInterceptor {

    /** 1초마다 도는 대결 스케줄러(battle.BattleTicker)가 도는 스레드의 이름 앞부분. */
    public static final String SCHEDULER_THREAD_PREFIX = "scheduling-";

    private final JsonMapper jsonMapper;
    private final List<Recorded> recorded = new CopyOnWriteArrayList<>();

    public BattleMessages(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        String destination = SimpMessageHeaderAccessor.getDestination(message.getHeaders());
        if (destination != null && (destination.startsWith("/topic/battles/") || destination.startsWith("/user/"))
                && message.getPayload() instanceof byte[] payload) {
            Map<String, Object> body = jsonMapper.readValue(payload, new TypeReference<>() {
            });
            recorded.add(new Recorded(destination, body, Thread.currentThread().getName()));
        }
        return message;
    }

    /** 이 대결의 토픽으로 보낸 소식. 보낸 순서대로다. 테스트가 구독을 확인하려고 보낸 소식(TEST_PROBE)은 뺀다. */
    public List<Map<String, Object>> toBattle(long battleId) {
        return messagesTo(topicOf(battleId)).map(Recorded::body).toList();
    }

    /** 이 대결의 토픽으로 보낸 소식 중 type인 것. */
    public List<Map<String, Object>> toBattle(long battleId, String type) {
        return toBattle(battleId).stream().filter(message -> type.equals(message.get("type"))).toList();
    }

    /**
     * 이 대결의 토픽으로 type 소식을 보낸 스레드의 이름. 보낸 순서대로다. 예를 들어 BATTLE_FINISHED를 보낸 스레드가 채점 결과를
     * 받은 스레드인지, 스케줄러의 스레드({@link #SCHEDULER_THREAD_PREFIX})인지 본다.
     */
    public List<String> sendersToBattle(long battleId, String type) {
        return messagesTo(topicOf(battleId))
                .filter(message -> type.equals(message.body().get("type")))
                .map(Recorded::thread)
                .toList();
    }

    /** userId에게만 보낸 소식(/user/queue/submissions). */
    public List<Map<String, Object>> toUser(long userId) {
        return messagesTo("/user/" + userId + "/queue/submissions").map(Recorded::body).toList();
    }

    private Stream<Recorded> messagesTo(String destination) {
        return recorded.stream()
                .filter(message -> message.destination().equals(destination))
                .filter(message -> !"TEST_PROBE".equals(message.body().get("type")));
    }

    private static String topicOf(long battleId) {
        return "/topic/battles/" + battleId;
    }

    /** @param thread 소식을 보낸 스레드의 이름 */
    private record Recorded(String destination, Map<String, Object> body, String thread) {
    }
}
