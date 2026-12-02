package com.codingbattle.api;

import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.amqp.autoconfigure.RabbitTemplateCustomizer;
import org.springframework.boot.amqp.autoconfigure.SimpleRabbitListenerContainerFactoryConfigurer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * 통합 테스트에서 RabbitMQ 쪽을 다루는 장치들. 워커 대신 요청을 받는 {@link FakeWorker}, 채점 이벤트를 세는
 * {@link SubmissionJudgedEvents}, 보내기를 일부러 실패시키는 {@link PublishFaults}.
 */
@TestConfiguration(proxyBeanMethods = false)
public class MessagingTestConfiguration {

    @Bean
    FakeWorker fakeWorker(RabbitTemplate rabbitTemplate) {
        return new FakeWorker(rabbitTemplate);
    }

    /**
     * 가짜 워커의 리스너 컨테이너. 진짜 워커처럼 요청을 하나씩 받고(prefetch 1) 다 끝낸 뒤에 직접 ack한다(MANUAL).
     * 테스트가 요청 하나를 붙잡아 두어도 다른 테스트의 요청은 계속 처리되도록 소비자를 넷 둔다. api의 리스너가 쓰는
     * 기본 컨테이너 팩토리(rabbitListenerContainerFactory)는 그대로 둔다.
     */
    @Bean(FakeWorker.CONTAINER_FACTORY)
    SimpleRabbitListenerContainerFactory fakeWorkerContainerFactory(
            SimpleRabbitListenerContainerFactoryConfigurer configurer, ConnectionFactory connectionFactory) {
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        configurer.configure(factory, connectionFactory);
        factory.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        factory.setPrefetchCount(1);
        factory.setConcurrentConsumers(4);
        return factory;
    }

    @Bean
    SubmissionJudgedEvents submissionJudgedEvents() {
        return new SubmissionJudgedEvents();
    }

    @Bean
    PublishFaults publishFaults() {
        return new PublishFaults();
    }

    @Bean
    RabbitTemplateCustomizer injectPublishFaults(PublishFaults publishFaults) {
        return rabbitTemplate -> rabbitTemplate.addBeforePublishPostProcessors(publishFaults);
    }
}
