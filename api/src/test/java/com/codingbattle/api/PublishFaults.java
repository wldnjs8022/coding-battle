package com.codingbattle.api;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessagePostProcessor;

/**
 * 아웃박스 릴레이가 RabbitMQ로 보내다 실패하는 상황을 만든다. RabbitTemplate이 메시지를 보내기 직전에 거치는
 * 후처리기(before-publish post processor)로 붙어서, 본문에 표시(marker)가 든 메시지면 보내지 않고 예외를 던진다.
 * 릴레이 입장에서는 send()가 예외로 끝난 것과 같다.
 */
public class PublishFaults implements MessagePostProcessor {

    private final Map<String, AtomicInteger> failingMarkers = new ConcurrentHashMap<>();

    /** 본문에 marker가 든 메시지를 보내려 하면 {@link #stopFailing}을 부를 때까지 매번 실패시킨다. */
    public void failWhileBodyContains(String marker) {
        failingMarkers.put(marker, new AtomicInteger());
    }

    public void stopFailing(String marker) {
        failingMarkers.remove(marker);
    }

    /** marker가 든 메시지를 보내려다 실패한 횟수. 실패시키는 중이 아니면 0이다. */
    public int failedAttempts(String marker) {
        AtomicInteger attempts = failingMarkers.get(marker);
        return attempts == null ? 0 : attempts.get();
    }

    @Override
    public Message postProcessMessage(Message message) {
        String body = new String(message.getBody(), StandardCharsets.UTF_8);
        failingMarkers.forEach((marker, attempts) -> {
            if (body.contains(marker)) {
                attempts.incrementAndGet();
                throw new AmqpException("Publish failure injected by the test (" + marker + ")");
            }
        });
        return message;
    }
}
