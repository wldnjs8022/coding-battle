package com.codingbattle.api.config;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

/**
 * 대결 소식을 브라우저에 밀어 주는 WebSocket(STOMP) 설정.
 *
 * <ul>
 *   <li>주소는 /ws 하나다. SockJS 없이 순수 WebSocket만 받는다. 개발할 때는 Vite 개발 서버가 /ws를 api로 넘겨 준다.</li>
 *   <li>브로커는 api 안의 단순한 메모리 브로커다(/topic, /queue). 서버를 두 대 띄우면 서로의 구독자에게 보낼 수 없다.
 *       그때는 Redis Pub/Sub 같은 바깥 중계가 필요하다(설계 문서의 선택 단계).</li>
 *   <li>/user로 시작하는 주소는 "그 사용자에게만"이다. 브라우저가 /user/queue/submissions를 구독하면 Spring이 그 연결만의
 *       큐로 바꿔 준다. 서버는 SimpMessagingTemplate#convertAndSendToUser(사용자 id, ...)로 보낸다.</li>
 *   <li>브라우저에서 서버로는 아무것도 받지 않는다. 그래서 애플리케이션 주소(/app)를 두지 않고, SEND 프레임도 막는다
 *       ({@link StompAuthorizationInterceptor}). 상태를 바꾸는 요청은 모두 REST다.</li>
 *   <li>하트비트는 서로 10초마다다. 소식이 오래 없어도 연결이 살아 있는지 알 수 있고, 끊긴 연결은 브로커가 정리한다.</li>
 *   <li>브라우저에서 오는 프레임(clientInboundChannel)과 브라우저로 가는 프레임(clientOutboundChannel)은 채널마다 따로 둔
 *       스레드 풀에서 처리한다({@link #configureClientInboundChannel}의 설명).</li>
 * </ul>
 *
 * <p>CORS(다른 출처의 연결)는 열지 않는다. 기본값은 "같은 출처만"이다. Vite 개발 서버를 거치면 Host와 Origin이 둘 다
 * localhost:5173이라 같은 출처다(web/vite.config.ts의 changeOrigin: false).
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private static final long HEARTBEAT_MILLIS = 10_000;

    private final StompAuthorizationInterceptor authorizationInterceptor;
    private final TaskScheduler messageBrokerTaskScheduler;

    /**
     * @param messageBrokerTaskScheduler 하트비트를 보내고 확인하는 스케줄러. @EnableWebSocketMessageBroker가 만드는 빈인데,
     *                                   그 빈을 만드는 설정이 이 클래스(WebSocketMessageBrokerConfigurer)를 먼저 필요로 한다.
     *                                   그래서 @Lazy로 받아 실제로 쓸 때 꺼낸다(Spring 문서가 권하는 방법).
     */
    public WebSocketConfig(StompAuthorizationInterceptor authorizationInterceptor,
            @Lazy @Qualifier("messageBrokerTaskScheduler") TaskScheduler messageBrokerTaskScheduler) {
        this.authorizationInterceptor = authorizationInterceptor;
        this.messageBrokerTaskScheduler = messageBrokerTaskScheduler;
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws");
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.enableSimpleBroker("/topic", "/queue")
                .setHeartbeatValue(new long[] {HEARTBEAT_MILLIS, HEARTBEAT_MILLIS})
                .setTaskScheduler(messageBrokerTaskScheduler);
        registry.setUserDestinationPrefix("/user");
        // 브로커가 연결마다 보내는 메시지의 순서를 지킨다. 보내는 일은 스레드 여러 개가 나눠 하므로, 그대로 두면 한
        // 트랜잭션에서 차례로 건 소식(예: 제출 결과 다음 종료)이 브라우저에 뒤바뀌어 닿을 수 있다.
        registry.setPreservePublishOrder(true);
    }

    /**
     * 브라우저에서 오는 프레임을 검사하고({@link StompAuthorizationInterceptor}), 이 채널만의 스레드 풀에서 처리한다.
     *
     * <p>스레드 풀을 직접 주는 이유(함정): Spring Boot의 WebSocket 설정은 AsyncTaskExecutor 빈이 하나뿐이면 그것을 두 채널의
     * 스레드로 쓴다. 이 앱에서 그 빈은 {@code @Scheduled}용 taskScheduler(config.SchedulingConfig, 스레드 둘)다. 그대로 두면
     * 모든 사용자의 STOMP 프레임(CONNECT, SUBSCRIBE, 하트비트, 소식)이 1초마다의 대결 확인, 아웃박스 릴레이와 그 두 스레드를
     * 나눠 쓴다. 그러면 프레임이 몰릴 때 시간 종료가 늦어지고, 릴레이가 RabbitMQ의 확인을 기다리는 동안 남은 한 스레드로
     * 모든 연결의 프레임을 처리하게 된다. Boot의 설정(순서 0)이 먼저 불리고 이 설정이 뒤에 불리므로, 여기서 정한 스레드가
     * 이긴다. {@code registration.taskExecutor()}로는 안 된다. Boot가 쓰는 {@code executor(...)}가 그것보다 우선한다.
     * (SchedulingConfigTest가 두 채널의 스레드가 taskScheduler가 아닌지 확인한다.)
     */
    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(authorizationInterceptor)
                .executor(channelExecutor("clientInboundChannel-"));
    }

    /** 브라우저로 가는 프레임도 이 채널만의 스레드 풀에서 보낸다({@link #configureClientInboundChannel}의 설명). */
    @Override
    public void configureClientOutboundChannel(ChannelRegistration registration) {
        registration.executor(channelExecutor("clientOutboundChannel-"));
    }

    /**
     * Spring이 채널에 스레드 풀을 따로 정하지 않았을 때 만드는 것과 같은 풀(CPU 수의 2배인 스레드, 놀면 줄어든다).
     * initialize()는 부르지 않는다. 돌려준 풀은 Spring이 채널의 빈(clientInboundChannelExecutor,
     * clientOutboundChannelExecutor)으로 등록해 시작하고 닫는다.
     */
    private static ThreadPoolTaskExecutor channelExecutor(String threadNamePrefix) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(Runtime.getRuntime().availableProcessors() * 2);
        executor.setAllowCoreThreadTimeOut(true);
        executor.setThreadNamePrefix(threadNamePrefix);
        return executor;
    }
}
