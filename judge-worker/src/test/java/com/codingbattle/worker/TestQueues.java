package com.codingbattle.worker;

import static org.assertj.core.api.Assertions.assertThat;

import com.codingbattle.common.judge.JudgeQueues;
import com.codingbattle.common.judge.JudgeRequestMessage;
import com.codingbattle.common.judge.JudgeResultMessage;
import com.rabbitmq.client.AMQP;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * 테스트에서 큐에 메시지를 넣고 꺼내 보는 도구.
 *
 * <p>요청은 api의 아웃박스 릴레이처럼 JSON 바이트에 content_type 하나만 붙여 보낸다(__TypeId__ 헤더 없음). 결과는
 * 아무 설정도 하지 않은 Jackson으로 읽는다. 그래서 이 도구를 쓰는 테스트는 모두 "주고받는 JSON 형식"도 함께 확인한다.
 */
final class TestQueues {

    /** 메시지 하나를 기다려 주는 최대 시간. 가짜 채점기라 보통 수십 ms 안에 온다. */
    static final Duration TIMEOUT = Duration.ofSeconds(15);
    /** 아무 설정도 하지 않은 Jackson. 받는 쪽(api)의 설정과 상관없이 읽히는 JSON인지 본다. */
    static final JsonMapper PLAIN_JSON = JsonMapper.builder().build();

    private static final AtomicLong SUBMISSION_IDS = new AtomicLong(1_000);

    /** RabbitMQ 컨테이너 안에서 rabbitmqctl list_queues가 돌려준 메시지 수. */
    record Counts(int ready, int unacked) {
    }

    private final RabbitTemplate rabbitTemplate;
    private final RabbitMQContainer rabbit;

    TestQueues(RabbitTemplate rabbitTemplate, RabbitMQContainer rabbit) {
        this.rabbitTemplate = rabbitTemplate;
        this.rabbit = rabbit;
    }

    /** 테스트끼리 겹치지 않는 제출 번호. 같은 judge.result 큐를 쓰므로 번호로 자기 소식을 골라낸다. */
    static long newSubmissionId() {
        return SUBMISSION_IDS.incrementAndGet();
    }

    /** 아웃박스 릴레이처럼 요청을 JSON 바이트로 보낸다. */
    void sendRequest(JudgeRequestMessage request) {
        sendRawRequest(PLAIN_JSON.writeValueAsString(request));
    }

    /**
     * 적어 둔 바이트를 그대로 judge.request에 넣는다. 관리 화면의 Publish message처럼 속성은 content_type 하나뿐이다.
     * Spring의 변환기를 거치지 않으려고 RabbitMQ 클라이언트의 채널로 바로 보낸다.
     */
    void sendRawRequest(String body) {
        sendRawRequest(body, "application/json");
    }

    /** {@link #sendRawRequest(String)}와 같되 content_type을 정한다. null이면 content_type 없이 보낸다. */
    void sendRawRequest(String body, String contentType) {
        AMQP.BasicProperties properties = new AMQP.BasicProperties.Builder().contentType(contentType).build();
        rabbitTemplate.execute(channel -> {
            channel.basicPublish("", JudgeQueues.REQUEST, properties, body.getBytes(StandardCharsets.UTF_8));
            return null;
        });
    }

    /** submissionId의 소식이 count개 올 때까지 judge.result에서 꺼낸다. 다른 제출의 소식은 버린다. */
    List<Message> receiveResults(long submissionId, int count) {
        return receiveResults(List.of(submissionId), count);
    }

    /** submissionIds에 든 제출들의 소식을 모두 합쳐 count개 받을 때까지 judge.result에서 꺼낸다. 다른 제출의 소식은 버린다. */
    List<Message> receiveResults(Collection<Long> submissionIds, int count) {
        List<Message> received = new ArrayList<>();
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (received.size() < count && System.nanoTime() < deadline) {
            Message message = rabbitTemplate.receive(JudgeQueues.RESULT, 200);
            if (message != null && submissionIds.contains(read(message).submissionId())) {
                received.add(message);
            }
        }
        assertThat(received).as("results for submissions %s", submissionIds).hasSize(count);
        return received;
    }

    /** {@link #receiveResults}로 꺼낸 소식을 읽은 것. */
    List<JudgeResultMessage> results(long submissionId, int count) {
        return results(List.of(submissionId), count);
    }

    /** {@link #receiveResults(Collection, int)}로 꺼낸 소식을 읽은 것. */
    List<JudgeResultMessage> results(Collection<Long> submissionIds, int count) {
        return receiveResults(submissionIds, count).stream().map(TestQueues::read).toList();
    }

    /** wait 동안 submissionId의 소식이 더 오지 않는지 본다. */
    void expectNoMoreResults(long submissionId, Duration wait) {
        expectNoMoreResults(List.of(submissionId), wait);
    }

    /** wait 동안 submissionIds 가운데 어느 것의 소식도 더 오지 않는지 본다. */
    void expectNoMoreResults(Collection<Long> submissionIds, Duration wait) {
        long deadline = System.nanoTime() + wait.toNanos();
        while (System.nanoTime() < deadline) {
            Message message = rabbitTemplate.receive(JudgeQueues.RESULT, 200);
            if (message != null) {
                assertThat(submissionIds).as("unexpected result %s", read(message))
                        .doesNotContain(read(message).submissionId());
            }
        }
    }

    /** judge.request.dlq에서 본문이 bodyMatches를 만족하는 메시지가 올 때까지 꺼낸다. 다른 메시지는 버린다. */
    Message receiveDeadLetter(Predicate<String> bodyMatches) {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (System.nanoTime() < deadline) {
            Message message = rabbitTemplate.receive(JudgeQueues.REQUEST_DLQ, 200);
            if (message != null && bodyMatches.test(new String(message.getBody(), StandardCharsets.UTF_8))) {
                return message;
            }
        }
        throw new AssertionError("no matching message reached " + JudgeQueues.REQUEST_DLQ + " within " + TIMEOUT);
    }

    /**
     * 큐에 쌓인 메시지 수(ready)와 consumer가 가져가 아직 ack하지 않은 수(unacked). rabbitmqctl을 컨테이너 안에서 실행한다.
     * quorum queue는 이 숫자를 tick(테스트 컨테이너에서는 0.2초)마다 새로 모으므로, 바로 앞의 일이 아직 안 보일 수 있다.
     * 그래서 테스트는 이 값을 await로 기다려 확인한다.
     */
    Counts counts(String queue) {
        ExecResult result;
        try {
            result = rabbit.execInContainer("rabbitmqctl", "list_queues", "--quiet", "--no-table-headers",
                    "name", "messages_ready", "messages_unacknowledged");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        return result.getStdout().lines()
                .map(line -> line.split("\t"))
                .filter(columns -> columns[0].equals(queue))
                .map(columns -> new Counts(Integer.parseInt(columns[1].strip()), Integer.parseInt(columns[2].strip())))
                .findFirst()
                .orElseThrow(() -> new AssertionError("queue " + queue + " not listed: " + result));
    }

    /** queue에 붙어 있는 consumer 수. rabbitmqctl list_consumers를 컨테이너 안에서 실행한다. */
    int consumers(String queue) {
        ExecResult result;
        try {
            result = rabbit.execInContainer("rabbitmqctl", "list_consumers", "--quiet", "--no-table-headers",
                    "queue_name");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        assertThat(result.getExitCode()).as("rabbitmqctl list_consumers: %s", result).isZero();
        return (int) result.getStdout().lines().filter(line -> line.strip().equals(queue)).count();
    }

    static JudgeResultMessage read(Message message) {
        return PLAIN_JSON.readValue(message.getBody(), JudgeResultMessage.class);
    }
}
