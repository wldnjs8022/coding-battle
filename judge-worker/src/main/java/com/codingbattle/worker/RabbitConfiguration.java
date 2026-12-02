package com.codingbattle.worker;

import com.codingbattle.common.judge.JudgeQueues;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.config.ContainerCustomizer;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.boot.amqp.autoconfigure.RabbitTemplateCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * RabbitMQ 설정. 접속 정보, publisher confirm, 수동 ack, prefetch처럼 값만 정하면 되는 것은 application.yml의
 * spring.rabbitmq에 있고, 여기에는 코드로 만들어야 하는 빈만 둔다.
 */
@Configuration(proxyBeanMethods = false)
public class RabbitConfiguration {

    private static final Logger log = LoggerFactory.getLogger(RabbitConfiguration.class);

    /**
     * 채점에 쓰는 큐 넷. api도 같은 값(JudgeQueues.all())으로 선언하므로 둘 중 어느 쪽이 먼저 떠도 된다. 먼저 뜬 쪽이 큐를
     * 만들고, 나중에 뜬 쪽의 선언은 같은 큐가 있는지 확인만 한다. Spring Boot가 만든 RabbitAdmin이 RabbitMQ에 연결할
     * 때마다(끊겼다 다시 붙을 때도) 이 빈에 든 큐를 선언한다.
     */
    @Bean
    Declarables judgeQueues() {
        List<Queue> queues = JudgeQueues.all().entrySet().stream()
                .map(queue -> QueueBuilder.durable(queue.getKey()).withArguments(queue.getValue()).build())
                .toList();
        return new Declarables(queues);
    }

    /**
     * 메시지 본문을 JSON으로 바꾼다. Spring Boot가 이 빈을 RabbitTemplate(보낼 때)과 @RabbitListener(받을 때)에 끼워 준다.
     * 보낼 때 이 변환기가 content_type을 application/json으로 붙이고, 배달 모드는 Spring AMQP의 기본값인 persistent(디스크에
     * 남김)로 나간다. 관리 화면에서 결과 메시지를 열어 보면 헤더도 몇 개 보인다. __TypeId__(자바 클래스 이름)는 이 변환기가,
     * spring_*_correlation은 돌려받은 메시지를 짝짓는 Spring AMQP가 붙인 것이다. 받는 쪽(api)은 이 헤더들을 쓰지 않는다.
     *
     * <p>받을 때는 __TypeId__ 헤더가 아니라 @RabbitListener 메서드의 파라미터 타입(JudgeRequestMessage)으로 읽는다(변환기의
     * 기본값이 TypePrecedence.INFERRED다). api의 아웃박스 릴레이는 저장해 둔 JSON 바이트를 그대로 보내고, 관리 화면에서
     * 손으로 보낸 메시지에도 그런 헤더는 없기 때문이다. content_type은 JSON이거나 아예 없어야 한다. text/plain처럼 JSON이
     * 아닌 값이면 본문을 JSON으로 읽지 않아 변환에 실패하고, 그 요청은 채점하지 않고 바로 judge.request.dlq로 간다.
     * content_type이 없으면 Spring AMQP가 기본값 application/octet-stream으로 두는데, 이 변환기는 그 값을 JSON으로 여기고
     * 읽는다(assumeSupportedContentType의 기본값이 true다).
     */
    @Bean
    JacksonJsonMessageConverter jsonMessageConverter(JsonMapper jsonMapper) {
        return new JacksonJsonMessageConverter(jsonMapper);
    }

    /**
     * 워커를 끌 때 채점 중인 요청이 끝나기를 기다려 주는 시간(app.judge.shutdown-timeout). Spring AMQP의 기본값 5초는
     * 채점 하나(보통 1~10초)보다 짧아서, 조금만 늦어도 다 해 놓은 채점을 버리고 처음부터 다시 하게 된다.
     */
    @Bean
    ContainerCustomizer<SimpleMessageListenerContainer> shutdownTimeoutCustomizer(JudgeProperties judgeProperties) {
        return container -> container.setShutdownTimeout(judgeProperties.shutdownTimeout().toMillis());
    }

    /**
     * 넣을 큐가 없어 RabbitMQ가 돌려보낸 메시지(mandatory)를 로그에 남긴다. 결과(DONE)를 보낸 쪽은 CorrelationData로 따로
     * 알아채고 요청을 ack하지 않는다({@link JudgeResultPublisher}). 이 콜백이 없으면 Spring AMQP가 "no callback
     * available"이라는 알아보기 힘든 경고만 남긴다.
     */
    @Bean
    RabbitTemplateCustomizer returnedMessageLogger() {
        return template -> template.setReturnsCallback(returned -> log.warn(
                "RabbitMQ returned a message sent to queue '{}' ({} {}). Does the queue exist?",
                returned.getRoutingKey(), returned.getReplyCode(), returned.getReplyText()));
    }
}
