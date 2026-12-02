package com.codingbattle.api.battle;

import static org.awaitility.Awaitility.await;

import java.lang.reflect.Type;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandler;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 테스트에서 브라우저 대신 /ws에 붙는 STOMP 클라이언트. Spring의 WebSocketStompClient로 실제 서버(임의의 포트)에 진짜
 * WebSocket으로 연결한다. 받은 메시지는 JSON을 Map으로 읽어 구독마다 모아 둔다.
 *
 * <p>STOMP의 SUBSCRIBE에는 "구독됐다"는 대답이 없다(메모리 브로커는 RECEIPT를 보내지 않는다). 구독 직후에 서버가 보낸
 * 소식은 아직 등록되지 않은 구독을 지나칠 수 있다. 그래서 구독한 뒤에는 서버 쪽에서 표시용 소식(TEST_PROBE)을 보내 보고,
 * 그것이 도착하면 구독이 등록된 것으로 본다({@link Subscription#awaitReady}).
 */
final class StompTestClient {

    static final String PROBE_TYPE = "TEST_PROBE";

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private final WebSocketStompClient stompClient = new WebSocketStompClient(new StandardWebSocketClient());
    private final String url;
    private final JsonMapper jsonMapper;
    private final List<Connection> connections = new CopyOnWriteArrayList<>();

    StompTestClient(int port, JsonMapper jsonMapper) {
        this.url = "ws://127.0.0.1:" + port + "/ws";
        this.jsonMapper = jsonMapper;
    }

    /**
     * /ws에 연결하고 CONNECT를 보낸다.
     *
     * @param authorization CONNECT 프레임의 Authorization 헤더 값. null이면 헤더를 붙이지 않는다
     * @param origin        핸드셰이크(HTTP 요청)의 Origin 헤더. null이면 붙이지 않는다(브라우저가 아닌 클라이언트)
     */
    Connection connect(@Nullable String authorization, @Nullable String origin) {
        StompHeaders connectHeaders = new StompHeaders();
        if (authorization != null) {
            connectHeaders.add(HttpHeaders.AUTHORIZATION, authorization);
        }
        WebSocketHttpHeaders handshakeHeaders = new WebSocketHttpHeaders();
        if (origin != null) {
            handshakeHeaders.setOrigin(origin);
        }
        Connection connection = new Connection();
        connection.session = stompClient.connectAsync(url, handshakeHeaders, connectHeaders, connection);
        connections.add(connection);
        return connection;
    }

    Connection connect(@Nullable String authorization) {
        return connect(authorization, null);
    }

    /** 이 클라이언트로 맺은 연결을 모두 끊는다. */
    void disconnectAll() {
        for (Connection connection : connections) {
            // 서버가 거절한 연결은 예외로 끝나 있다. 그런 연결은 끊을 것이 없다.
            StompSession session = connection.session.exceptionally(failure -> null).getNow(null);
            if (session != null && session.isConnected()) {
                session.disconnect();
            }
        }
    }

    /** 연결 하나. CONNECT에 대한 서버의 대답(CONNECTED 또는 ERROR)과 연결이 끊긴 일을 기록한다. */
    final class Connection implements StompSessionHandler {

        private CompletableFuture<StompSession> session;
        private final List<String> errors = new CopyOnWriteArrayList<>();
        private volatile @Nullable Throwable transportError;

        /** 서버가 CONNECT를 받아들인 세션. */
        StompSession session() throws Exception {
            return session.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        }

        /** 연결 시도의 결과. 거절됐으면 예외로 끝난다. */
        CompletableFuture<StompSession> sessionFuture() {
            return session;
        }

        /** 서버가 보낸 ERROR 프레임들의 message 헤더. */
        List<String> errors() {
            return errors;
        }

        /** 서버가 연결을 끊었는지(ERROR를 보낸 뒤 서버가 연결을 닫는다). */
        boolean lost() {
            return transportError != null;
        }

        /** 서버가 ERROR를 보내고 연결을 끊을 때까지 기다린 뒤, 그 ERROR의 message를 돌려준다. */
        String awaitRejection() {
            await().atMost(TIMEOUT).until(() -> !errors.isEmpty() && lost());
            return errors.getFirst();
        }

        Subscription subscribe(String destination) throws Exception {
            Subscription subscription = new Subscription(destination);
            session().subscribe(destination, subscription);
            return subscription;
        }

        @Override
        public void afterConnected(StompSession session, StompHeaders connectedHeaders) {
        }

        @Override
        public void handleException(StompSession session, @Nullable StompCommand command, StompHeaders headers,
                byte[] payload, Throwable exception) {
            // 받은 프레임을 처리하다 테스트 쪽 코드가 실패했다. 서버의 거절과 섞이지 않게 다른 모양으로 남긴다.
            errors.add("client failed to handle " + command + ": " + exception);
        }

        @Override
        public void handleTransportError(StompSession session, Throwable exception) {
            transportError = exception;
        }

        @Override
        public Type getPayloadType(StompHeaders headers) {
            return byte[].class;
        }

        /** 연결 단위로 오는 프레임은 ERROR뿐이다(구독의 MESSAGE는 Subscription이 받는다). */
        @Override
        public void handleFrame(StompHeaders headers, @Nullable Object payload) {
            errors.add(String.valueOf(headers.getFirst("message")));
        }
    }

    /** 구독이 등록됐는지 확인하려고 서버 쪽에서 보내는 표시용 소식. JSON은 {"type": "TEST_PROBE"}다. */
    record Probe(String type) {

        Probe() {
            this(PROBE_TYPE);
        }
    }

    /** 구독 하나. 받은 메시지를 도착한 순서대로 모은다. 표시용 소식(TEST_PROBE)은 따로 센다. */
    final class Subscription implements StompFrameHandler {

        private final String destination;
        private final List<Map<String, Object>> received = new CopyOnWriteArrayList<>();
        private volatile boolean probed;

        private Subscription(String destination) {
            this.destination = destination;
        }

        /** 받은 소식(표시용 소식은 뺀다). */
        List<Map<String, Object>> received() {
            return received;
        }

        /** 받은 소식 중 type인 것. */
        List<Map<String, Object>> received(String type) {
            return received.stream().filter(message -> type.equals(message.get("type"))).toList();
        }

        /** type인 소식이 count개 올 때까지 기다린다. */
        List<Map<String, Object>> awaitReceived(String type, int count) {
            return await().atMost(TIMEOUT).until(() -> received(type), messages -> messages.size() >= count);
        }

        /**
         * 서버가 이 구독을 등록할 때까지 기다린다. sendProbe는 서버 쪽에서 이 구독의 주소로 표시용 소식을 보내는 일이다.
         * 도착할 때까지 0.2초마다 다시 보낸다.
         */
        void awaitReady(Runnable sendProbe) {
            await().atMost(TIMEOUT).pollInterval(Duration.ofMillis(200)).until(() -> {
                sendProbe.run();
                return probed;
            });
        }

        @Override
        public Type getPayloadType(StompHeaders headers) {
            return byte[].class;
        }

        @Override
        public void handleFrame(StompHeaders headers, @Nullable Object payload) {
            Map<String, Object> message = jsonMapper.readValue((byte[]) payload, new TypeReference<>() {
            });
            if (PROBE_TYPE.equals(message.get("type"))) {
                probed = true;
            } else {
                received.add(message);
            }
        }

        @Override
        public String toString() {
            return "Subscription[" + destination + "]";
        }
    }
}
