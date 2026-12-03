package com.codingbattle.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;

/**
 * 애플리케이션 전체를 실제 MySQL, RabbitMQ(Testcontainers)와 함께 띄우는 테스트에 붙인다.
 *
 * <p>이 애너테이션을 붙인 테스트는 모두 설정이 같아서 Spring이 컨텍스트를 한 번만 만들어 재사용하고,
 * MySQL과 RabbitMQ 컨테이너도 하나씩만 뜬다. 그 대신 테스트끼리 DB와 큐를 함께 쓰므로 닉네임이나 제출 코드 같은
 * 데이터는 테스트마다 다르게 쓴다. 문제는 실제 problems/ 대신 고정된 테스트용 폴더에서 읽는다. 실제 문제를 고치거나
 * 추가해도 테스트 결과가 흔들리지 않게 하려는 것이다.
 *
 * <p>테스트 대부분은 서버 없이 요청을 흉내 내는 MockMvc를 쓴다. MockMvc가 흉내 내지 못하는 서블릿 컨테이너의
 * 동작(예: 에러를 /error로 다시 보내기)은 실제 HTTP로 확인해야 해서, 임의의 빈 포트에 실제 서버도 띄운다.
 *
 * <p>아웃박스 릴레이도 진짜로 돈다. 제출하면 채점 요청이 테스트용 RabbitMQ의 judge.request로 나가고, judge-worker 대신
 * {@link FakeWorker}가 받아 결과를 judge.result로 돌려보낸다. 테스트가 결과를 정해 두거나 채점을 잠시 붙잡아 둘 수 있다.
 *
 * <p>대결 코드는 시스템 시계 대신 테스트가 손으로 돌리는 {@link TestClock}을 쓴다. 1초마다 도는 대결 스케줄러도 진짜로
 * 돌므로, 시계를 앞으로 돌리면 1초 안에 시간 종료나 조기 종료가 처리된다.
 *
 * <p>AI 힌트는 Claude 대신 {@link FakeAiHintClient}가 답한다. 진짜 Claude 클라이언트는 app.ai-hint.enabled=true일 때만 생기므로
 * 여기서 그 값을 끈다. 환경 변수(APP_AI_HINT_ENABLED)로 켜 두었어도 테스트의 설정이 이긴다. 그래서 셸에 ANTHROPIC_API_KEY가
 * 있어도 빌드는 Anthropic을 부르지 않는다(build.gradle은 테스트 JVM에 그 환경 변수를 아예 넘기지 않는다).
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {"app.problems.dir=" + IntegrationTest.PROBLEMS_FIXTURE_DIR, "app.ai-hint.enabled=false"})
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, MessagingTestConfiguration.class, BattleTestConfiguration.class})
public @interface IntegrationTest {

    /** 테스트용 문제 두 개(max-number, sum-two). Gradle은 테스트를 api/ 폴더에서 실행하므로 그 기준 경로다. */
    String PROBLEMS_FIXTURE_DIR = "src/test/resources/problems-fixture";
}
