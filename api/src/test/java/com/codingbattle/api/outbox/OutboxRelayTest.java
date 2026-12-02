package com.codingbattle.api.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.rabbitmq.client.AuthenticationFailureException;
import java.net.ConnectException;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.amqp.AmqpAuthenticationException;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.AmqpIOException;
import org.springframework.amqp.AmqpTimeoutException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory.ConfirmType;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

/**
 * 릴레이가 RabbitMQ의 대답마다 sent_at을 제대로 다루는지 본다. Spring, DB, RabbitMQ 없이 가짜 둘을 넣는다. 가짜
 * RabbitTemplate은 메시지마다 정해 둔 대답(ack, nack, 돌려보냄, 대답 없음, 예외)을 하고, 가짜 저장소는 안 보낸 행을
 * 내주고 sent_at을 적으라는 요청을 기록한다. 진짜 RabbitMQ로 보내는 흐름은 OutboxTest가 본다.
 */
class OutboxRelayTest {

    private static final Duration CONFIRM_TIMEOUT = Duration.ofMillis(300);
    private static final Duration CONNECT_RETRY_DELAY = Duration.ofMillis(500);

    private final FakeOutboxRepository outbox = new FakeOutboxRepository();
    private final FakeRabbitTemplate rabbit = new FakeRabbitTemplate(true);
    private final OutboxRelay relay =
            new OutboxRelay(outbox, rabbit, new OutboxProperties(100, CONFIRM_TIMEOUT, CONNECT_RETRY_DELAY));

    @Test
    void sendsTheStoredJsonAsIsToTheQueueOfItsType() {
        outbox.unsent = List.of(event(7, "{\"submissionId\": 3, \"code\": \"한글\"}"));

        relay.relay();

        Sent sent = rabbit.sent.getFirst();
        assertThat(sent.exchange()).isEmpty();
        assertThat(sent.routingKey()).isEqualTo("judge.request");
        assertThat(new String(sent.message().getBody(), StandardCharsets.UTF_8))
                .isEqualTo("{\"submissionId\": 3, \"code\": \"한글\"}");
        MessageProperties properties = sent.message().getMessageProperties();
        assertThat(properties.getContentType()).isEqualTo("application/json");
        assertThat(properties.getDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(properties.getMessageId()).isEqualTo("outbox-7");
        assertThat(outbox.markedSent).containsExactly(List.of(7L));
    }

    @Test
    void onlyMessagesTheBrokerAcceptedAreMarkedSent() {
        outbox.unsent = List.of(event(1), event(2), event(3), event(4));
        rabbit.answers.put("outbox-2", (message, correlation) -> confirm(correlation, false));
        // 넣을 큐가 없으면 RabbitMQ는 메시지를 돌려보낸 뒤 ack를 보낸다. ack만 보고 보냈다고 치면 메시지를 잃는다.
        rabbit.answers.put("outbox-3", (message, correlation) -> {
            correlation.setReturned(new ReturnedMessage(message, 312, "NO_ROUTE", "", "judge.request"));
            confirm(correlation, true);
        });
        // 확인이 끝내 오지 않는다.
        rabbit.answers.put("outbox-4", (message, correlation) -> {
        });

        relay.relay();

        assertThat(outbox.markedSent).containsExactly(List.of(1L));
    }

    @Test
    void messageThatFailsToSendDoesNotHoldBackTheOthers() {
        outbox.unsent = List.of(event(1), event(2));
        rabbit.answers.put("outbox-1", (message, correlation) -> {
            throw new AmqpException("channel error");
        });

        relay.relay();

        assertThat(outbox.markedSent).containsExactly(List.of(2L));
    }

    @Test
    void whenTheBrokerIsUnreachableTheRoundStopsAndTheRelayWaitsBeforeTryingAgain() {
        outbox.unsent = List.of(event(1), event(2), event(3));
        rabbit.answers.put("outbox-2", (message, correlation) -> {
            throw new AmqpConnectException(new ConnectException("Connection refused"));
        });

        relay.relay();

        // 연결이 안 되면 3번은 보내 보지도 않는다. 앞서 보내 확인까지 받은 1번은 보낸 것으로 적는다.
        assertThat(rabbit.sent).extracting(sent -> sent.message().getMessageProperties().getMessageId())
                .containsExactly("outbox-1", "outbox-2");
        assertThat(outbox.markedSent).containsExactly(List.of(1L));

        // 쉬는 동안에는 DB도 RabbitMQ도 건드리지 않는다.
        relay.relay();
        assertThat(outbox.findCalls).isOne();

        // 쉬는 시간이 지나면 남은 행을 다시 보낸다.
        rabbit.answers.clear();
        outbox.unsent = List.of(event(2), event(3));
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            relay.relay();
            assertThat(outbox.markedSent).containsExactly(List.of(1L), List.of(2L, 3L));
        });
    }

    /**
     * 연결을 거절당했을 때만 RabbitMQ에 닿지 못한 것이 아니다. 로그인을 거절당해도, 핸드셰이크가 끝나지 않아도, 연결이
     * 끊겨도 남은 행마다 같은 실패를 되풀이하므로 이번 차례를 멈추고 쉰다.
     */
    @ParameterizedTest
    @MethodSource("otherWaysOfNotReachingTheBroker")
    void notReachingTheBrokerForOtherReasonsAlsoStopsTheRoundAndPausesTheRelay(AmqpException failure) {
        outbox.unsent = List.of(event(1), event(2), event(3));
        rabbit.answers.put("outbox-2", (message, correlation) -> {
            throw failure;
        });

        relay.relay();

        assertThat(rabbit.sent).extracting(sent -> sent.message().getMessageProperties().getMessageId())
                .containsExactly("outbox-1", "outbox-2");
        assertThat(outbox.markedSent).containsExactly(List.of(1L));

        // 쉬는 동안에는 안 보낸 행을 읽지도 않는다.
        relay.relay();
        assertThat(outbox.findCalls).isOne();
    }

    /** RabbitExceptionTranslator가 연결할 때 난 예외를 바꿔 주는 모양 그대로 만든다. */
    static Stream<Named<AmqpException>> otherWaysOfNotReachingTheBroker() {
        return Stream.of(
                Named.of("login refused", new AmqpAuthenticationException(
                        new AuthenticationFailureException("ACCESS_REFUSED - Login was refused"))),
                Named.of("handshake timed out", new AmqpTimeoutException(new TimeoutException())),
                Named.of("connection reset", new AmqpIOException(new SocketException("Connection reset"))));
    }

    @Test
    void nothingToSendSendsNothing() {
        relay.relay();

        assertThat(rabbit.sent).isEmpty();
        assertThat(outbox.markedSent).isEmpty();
    }

    @Test
    void refusesToStartWithoutPublisherConfirms() {
        RabbitTemplate withoutConfirms = new FakeRabbitTemplate(false);
        OutboxProperties properties = new OutboxProperties(100, CONFIRM_TIMEOUT, CONNECT_RETRY_DELAY);

        assertThatThrownBy(() -> new OutboxRelay(outbox, withoutConfirms, properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("spring.rabbitmq.publisher-confirm-type=correlated");
    }

    private static OutboxEvent event(long id) {
        return event(id, "{\"submissionId\": " + (100 + id) + "}");
    }

    private static OutboxEvent event(long id, String payload) {
        return new OutboxEvent(id, 100 + id, OutboxEventType.JUDGE_REQUESTED, payload);
    }

    /** RabbitMQ가 받았다(ack) 또는 못 받았다(nack)고 알린다. */
    private static void confirm(CorrelationData correlation, boolean ack) {
        correlation.getFuture().complete(new CorrelationData.Confirm(ack, ack ? null : "rejected"));
    }

    private record Sent(String exchange, String routingKey, Message message) {
    }

    /** send()만 바꾼 RabbitTemplate. 메시지마다 정해 둔 대답을 한다. 정하지 않은 메시지는 ack다. 어디에도 연결하지 않는다. */
    private static class FakeRabbitTemplate extends RabbitTemplate {

        /** messageId("outbox-{id}")마다 RabbitMQ가 할 대답. */
        final Map<String, BiConsumer<Message, CorrelationData>> answers = new HashMap<>();
        final List<Sent> sent = new ArrayList<>();

        FakeRabbitTemplate(boolean publisherConfirms) {
            super(connectionFactory(publisherConfirms));
        }

        /** 릴레이가 publisher confirm이 켜졌는지 묻는 데만 쓴다. 만들기만 해서는 연결하지 않는다. */
        private static CachingConnectionFactory connectionFactory(boolean publisherConfirms) {
            CachingConnectionFactory connectionFactory = new CachingConnectionFactory("localhost");
            connectionFactory.setPublisherConfirmType(publisherConfirms ? ConfirmType.CORRELATED : ConfirmType.NONE);
            return connectionFactory;
        }

        @Override
        public void send(String exchange, String routingKey, Message message, CorrelationData correlationData) {
            sent.add(new Sent(exchange, routingKey, message));
            answers.getOrDefault(message.getMessageProperties().getMessageId(), (m, c) -> confirm(c, true))
                    .accept(message, correlationData);
        }
    }

    /** DB 대신 정해 둔 행을 내주고, sent_at을 적으라는 요청을 부를 때마다 기록한다. */
    private static class FakeOutboxRepository extends OutboxRepository {

        List<OutboxEvent> unsent = List.of();
        int findCalls;
        final List<List<Long>> markedSent = new ArrayList<>();

        FakeOutboxRepository() {
            super(null, null); // DB를 쓰는 메서드는 아래에서 모두 바꿔 두었다
        }

        @Override
        public List<OutboxEvent> findUnsent(int limit) {
            findCalls++;
            return unsent;
        }

        @Override
        public int markSent(Collection<Long> ids, Instant sentAt) {
            markedSent.add(List.copyOf(ids));
            return ids.size();
        }
    }
}
