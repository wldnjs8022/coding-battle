package com.codingbattle.api.config;

import com.codingbattle.api.battle.BattleRepository;
import com.codingbattle.api.support.ErrorCode;
import java.security.Principal;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

/**
 * 브라우저가 보낸 STOMP 프레임을 브로커에 넘기기 전에 검사한다. 통과하지 못하면 예외를 던지고, Spring은 그 메시지를 담은
 * ERROR 프레임을 보낸 뒤 연결을 닫는다.
 *
 * <ul>
 *   <li>CONNECT: {@code Authorization: Bearer <JWT>} 헤더를 REST와 같은 JwtDecoder(서명, 만료, 발급자)로 확인한다.
 *       통과하면 이 연결의 사용자를 정한다. 이름(Principal#getName)은 토큰의 subject, 곧 사용자 id다. 이후 같은 연결의
 *       프레임에는 Spring이 이 사용자를 붙여 준다. WebSocket 연결을 맺는 HTTP 요청(핸드셰이크)에는 브라우저가 헤더를 붙일
 *       수 없어서, 토큰은 연결한 뒤 CONNECT 프레임으로 받는다.</li>
 *   <li>SUBSCRIBE: /topic/battles/{id}는 그 대결의 참가자만, /user/queue/submissions는 로그인한 누구나 구독할 수 있다.
 *       그 밖의 주소는 거절한다. 한 연결(WebSocket 세션)에서 받는 SUBSCRIBE는 {@value #MAX_SUBSCRIPTIONS_PER_SESSION}번까지다.
 *       웹은 연결마다 두 번 구독하고, 다시 연결하면 새 세션이라 처음부터 센다. 구독을 그만둬도(UNSUBSCRIBE) 줄지 않는다.
 *       막지 않으면 연결 하나가 같은 주소를 몇만 번 구독할 수 있다. 메모리 브로커는 한 세션의 같은 주소 구독이 하나 늘
 *       때마다 그 구독 id 목록을 통째로 복사하므로 비용이 구독 수의 제곱으로 늘고, 소식 하나도 구독 수만큼 나간다. 그동안
 *       채점 결과를 반영하는 스레드나 다른 사람의 연결이 기다린다. 대결 토픽의 참가자 확인(DB 조회)보다 먼저 세므로 그
 *       조회도 연결마다 이만큼으로 묶인다.</li>
 *   <li>SEND: 거절한다. 상태를 바꾸는 요청은 모두 REST로 받는다. 막지 않으면 브라우저가 /topic/battles/{id}나
 *       /user/{id}/queue/submissions로 메시지를 보내, 브로커가 그것을 다른 사람에게 그대로 나눠 준다(가짜 소식).</li>
 *   <li>UNSUBSCRIBE, DISCONNECT, 하트비트는 통과시킨다. 그 밖의 명령(ACK, BEGIN 등)은 쓰지 않으므로 거절한다.</li>
 * </ul>
 */
@Component
public class StompAuthorizationInterceptor implements ChannelInterceptor {

    /** 한 연결(WebSocket 세션)에서 받는 SUBSCRIBE의 최대 수. 웹에는 둘이면 된다. */
    static final int MAX_SUBSCRIPTIONS_PER_SESSION = 8;

    private static final String BEARER_PREFIX = "Bearer ";
    private static final Pattern BATTLE_TOPIC = Pattern.compile("/topic/battles/(\\d{1,18})");
    private static final String MY_SUBMISSIONS = "/user/queue/submissions";
    /** 이 연결에서 받은 SUBSCRIBE 수를 세 두는 세션 속성의 이름. */
    private static final String SUBSCRIBE_COUNT = StompAuthorizationInterceptor.class.getName() + ".subscribeCount";

    private final JwtDecoder jwtDecoder;
    private final BattleRepository battleRepository;

    public StompAuthorizationInterceptor(JwtDecoder jwtDecoder, BattleRepository battleRepository) {
        this.jwtDecoder = jwtDecoder;
        this.battleRepository = battleRepository;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null) {
            return message;
        }
        StompCommand command = accessor.getCommand();
        if (command == null) {
            // 명령이 없는 프레임은 하트비트뿐이다. 브로커가 연결이 살아 있는지 보는 데 쓴다.
            if (accessor.getMessageType() == SimpMessageType.HEARTBEAT) {
                return message;
            }
            throw reject(message, "알 수 없는 프레임이에요.");
        }
        switch (command) {
            case CONNECT, STOMP -> accessor.setUser(authenticate(accessor.getFirstNativeHeader("Authorization"), message));
            case SUBSCRIBE -> {
                countSubscription(accessor.getSessionAttributes(), message);
                authorizeSubscription(accessor.getDestination(), accessor.getUser(), message);
            }
            case UNSUBSCRIBE, DISCONNECT -> {
                // 구독을 그만두거나 연결을 끊는 것은 누구나 할 수 있다.
            }
            case SEND -> throw reject(message, "서버로는 메시지를 보낼 수 없어요. 요청은 REST로 보내 주세요.");
            default -> throw reject(message, "쓰지 않는 STOMP 명령이에요: " + command);
        }
        return message;
    }

    private Principal authenticate(@Nullable String authorization, Message<?> message) {
        if (authorization == null || !authorization.startsWith(BEARER_PREFIX)) {
            throw reject(message, ErrorCode.UNAUTHORIZED.getDetail());
        }
        try {
            Jwt jwt = jwtDecoder.decode(authorization.substring(BEARER_PREFIX.length()).strip());
            // REST와 같은 인증 객체다. getName()은 토큰의 subject(사용자 id)다.
            return new JwtAuthenticationToken(jwt);
        } catch (JwtException e) {
            // 위조, 만료, 다른 발급자, JWT가 아닌 문자열 모두 여기로 온다. 이유는 알려 주지 않는다(REST의 401과 같다).
            throw reject(message, ErrorCode.UNAUTHORIZED.getDetail());
        }
    }

    /**
     * 이 연결에서 받은 SUBSCRIBE를 하나 더 세고, 한도를 넘으면 거절한다. 수는 WebSocket 세션의 속성(여러 스레드가 함께 써도
     * 되는 ConcurrentHashMap)에 AtomicInteger로 둔다. 세션이 닫히면 함께 사라진다.
     */
    private static void countSubscription(@Nullable Map<String, Object> sessionAttributes, Message<?> message) {
        if (sessionAttributes == null) {
            // WebSocket 연결로 온 프레임에는 늘 세션 속성이 있다. 없으면 셀 수 없으므로 받지 않는다.
            throw reject(message, "구독할 수 없는 연결이에요.");
        }
        AtomicInteger count = (AtomicInteger) sessionAttributes.computeIfAbsent(SUBSCRIBE_COUNT, key -> new AtomicInteger());
        if (count.incrementAndGet() > MAX_SUBSCRIPTIONS_PER_SESSION) {
            throw reject(message, "한 연결에서는 " + MAX_SUBSCRIPTIONS_PER_SESSION + "번까지 구독할 수 있어요.");
        }
    }

    private void authorizeSubscription(@Nullable String destination, @Nullable Principal user, Message<?> message) {
        Long userId = userIdOf(user);
        if (userId == null) {
            // CONNECT를 통과해야 SUBSCRIBE가 오므로 보통은 일어나지 않는다.
            throw reject(message, ErrorCode.UNAUTHORIZED.getDetail());
        }
        if (MY_SUBMISSIONS.equals(destination)) {
            return; // Spring이 이 사용자의 연결마다 따로 있는 큐로 바꿔 주므로 남의 결과는 받을 수 없다.
        }
        Matcher battleTopic = destination == null ? null : BATTLE_TOPIC.matcher(destination);
        if (battleTopic != null && battleTopic.matches()) {
            long battleId = Long.parseLong(battleTopic.group(1));
            if (!battleRepository.isParticipant(battleId, userId)) {
                // REST(GET /api/battles/{id})처럼 참가자가 아니면 대결이 있는지조차 알려 주지 않는다.
                throw reject(message, ErrorCode.BATTLE_NOT_FOUND.getDetail());
            }
            return;
        }
        throw reject(message, "구독할 수 없는 주소예요: " + destination);
    }

    private static @Nullable Long userIdOf(@Nullable Principal user) {
        if (user == null) {
            return null;
        }
        try {
            return Long.parseLong(user.getName());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 거절. MessagingException은 메시지 채널이 감싸지 않고 그대로 던지므로, 이 문장이 ERROR 프레임의 message 헤더에
     * 그대로 들어간다(다른 예외는 "Failed to send message to ..."로 감싸진다).
     */
    private static MessagingException reject(Message<?> message, String reason) {
        return new MessagingException(message, reason);
    }
}
