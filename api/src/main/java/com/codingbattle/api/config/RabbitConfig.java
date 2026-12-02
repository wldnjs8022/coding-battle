package com.codingbattle.api.config;

import com.codingbattle.common.judge.JudgeQueues;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.boot.amqp.autoconfigure.RabbitTemplateCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * RabbitMQ 설정. 접속 정보와 publisher confirm, mandatory는 application.yml의 spring.rabbitmq에 있다.
 *
 * <p>RabbitMQ가 꺼져 있어도 api는 뜬다(RabbitMQ 없이 띄워서 확인했다). 리스너 컨테이너는 시작할 때 연결해 보고, 실패하면
 * "Broker not available"과 연결 실패 로그(ERROR도 섞여 있다)만 남긴 채 넘어간 뒤 5초마다 다시 연결해 본다. 큐 선언은
 * RabbitAdmin이 연결될 때 한다. 그동안 들어온 제출은 아웃박스에 쌓이고, 아웃박스 릴레이도 5초씩 쉬어 가며 다시 보내 본다.
 * RabbitMQ가 다시 뜨면 큐가 선언되고 쌓인 요청이 나간다.
 */
@Configuration(proxyBeanMethods = false)
public class RabbitConfig {

    private static final Logger log = LoggerFactory.getLogger(RabbitConfig.class);

    /**
     * 채점에 쓰는 큐 네 개. Spring Boot가 만든 RabbitAdmin이 RabbitMQ에 연결될 때마다 이 목록대로 큐를 선언한다.
     *
     * <p>워커도 같은 목록({@link JudgeQueues#all()})으로 선언하므로 어느 쪽이 먼저 떠도 된다. 이미 있는 큐를 같은 인자로
     * 다시 선언하면 아무 일도 일어나지 않는다. 연결이 끊겼다가 다시 붙을 때도 다시 선언하므로, 그사이 누가 관리 화면에서
     * 큐를 지웠어도 되살아난다.
     */
    @Bean
    Declarables judgeQueues() {
        return new Declarables(JudgeQueues.all().entrySet().stream()
                .map(queue -> QueueBuilder.durable(queue.getKey()).withArguments(queue.getValue()).build())
                .toList());
    }

    /**
     * 메시지 본문을 JSON으로 읽고 쓰는 변환기. Spring Boot가 이 빈을 리스너와 RabbitTemplate에 꽂아 준다.
     *
     * <p>리스너는 본문을 메서드 매개변수의 타입(예: JudgeResultMessage)으로 읽는다. 그래서 보낸 쪽이 타입을 알려 주는
     * __TypeId__ 헤더를 붙이지 않아도 된다. content_type만 application/json이면 관리 화면에서 손으로 보낸 메시지도 읽는다.
     * Spring Boot가 만든 JsonMapper(Jackson 3)를 그대로 써서 HTTP 요청을 읽을 때와 같은 설정으로 읽는다.
     */
    @Bean
    MessageConverter jsonMessageConverter(JsonMapper jsonMapper) {
        return new JacksonJsonMessageConverter(jsonMapper);
    }

    /**
     * 넣을 큐가 없어 RabbitMQ가 돌려보낸 메시지(mandatory)를 로그에 남긴다. 아웃박스 릴레이는 돌려받은 메시지를 보내지 못한
     * 것으로 치고 다음 차례에 다시 보낸다. 누가 큐를 지웠는데 아직 다시 선언되지 않았을 때 이렇게 된다.
     */
    @Bean
    RabbitTemplateCustomizer logReturnedMessages() {
        return rabbitTemplate -> rabbitTemplate.setReturnsCallback(returned -> log.warn(
                "RabbitMQ returned a message it could not route: exchange='{}', routingKey='{}', reply={} {}",
                returned.getExchange(), returned.getRoutingKey(), returned.getReplyCode(), returned.getReplyText()));
    }
}
