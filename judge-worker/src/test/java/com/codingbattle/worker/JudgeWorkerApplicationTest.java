package com.codingbattle.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.codingbattle.common.judge.JudgeQueues;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.core.type.TypeReference;

/**
 * 워커가 뜨면 RabbitMQ에 무엇이 생기는지 확인한다. 큐는 관리 화면의 HTTP API로, consumer는 rabbitmqctl로 본다.
 */
@WorkerIntegrationTest
class JudgeWorkerApplicationTest {

    @Autowired
    RabbitMQContainer rabbit;

    @Test
    void declaresAllFourQueuesWithTheArgumentsTheApiAlsoUses() throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        for (Map.Entry<String, Map<String, Object>> queue : JudgeQueues.all().entrySet()) {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create(rabbit.getHttpUrl() + "/api/queues/%2F/" + queue.getKey()))
                    .header("Authorization", basicAuth(rabbit.getAdminUsername(), rabbit.getAdminPassword()))
                    .build();

            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());

            assertThat(response.statusCode()).as("GET queue %s", queue.getKey()).isEqualTo(200);
            Map<String, Object> info = TestQueues.PLAIN_JSON.readValue(response.body(), new TypeReference<>() { });
            assertThat(info).containsEntry("type", "quorum").containsEntry("durable", true);
            // 인자가 하나라도 다르면 나중에 뜬 쪽(api 또는 워커)의 선언이 PRECONDITION_FAILED로 거절된다.
            assertThat(info.get("arguments")).as("arguments of %s", queue.getKey()).isEqualTo(queue.getValue());
        }
    }

    @Test
    void takesRequestsWithTwoConsumersThatEachHoldOneUnackedMessage() {
        await().atMost(TestQueues.TIMEOUT).untilAsserted(() -> {
            ExecResult result = rabbit.execInContainer("rabbitmqctl", "list_consumers", "--quiet",
                    "--no-table-headers", "queue_name", "ack_required", "prefetch_count");
            List<String> requestConsumers = result.getStdout().lines()
                    .filter(line -> line.startsWith(JudgeQueues.REQUEST + "\t"))
                    .toList();
            // concurrency 2: consumer 둘. ack_required true: 받은 메시지를 ack해야 지워진다. prefetch 1: 하나씩만 가져간다.
            assertThat(requestConsumers).containsExactly("judge.request\ttrue\t1", "judge.request\ttrue\t1");
        });
    }

    private static String basicAuth(String username, String password) {
        String credentials = username + ":" + password;
        return "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
    }
}
