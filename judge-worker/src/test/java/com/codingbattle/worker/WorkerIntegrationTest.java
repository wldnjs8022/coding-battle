package com.codingbattle.worker;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * 워커 전체를 진짜 RabbitMQ(Testcontainers)와 함께 띄우는 테스트에 붙인다.
 *
 * <p>이 애너테이션을 붙인 테스트는 설정이 모두 같아서 Spring이 컨텍스트를 한 번만 만들어 재사용하고, RabbitMQ
 * 컨테이너도 하나만 뜬다. 그 대신 큐를 함께 쓰므로 테스트마다 다른 제출 번호({@link TestQueues#newSubmissionId()})와
 * 다른 코드({@link FakeJudge#uniqueCode})를 쓴다.
 *
 * <p>채점은 Docker 대신 {@link FakeJudge}가 한다. 문제는 실제 problems/ 대신 고정된 테스트용 폴더에서 읽는다.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(properties = "app.problems.dir=" + WorkerIntegrationTest.PROBLEMS_FIXTURE_DIR)
@Import({TestcontainersConfiguration.class, FakeJudgeConfiguration.class})
public @interface WorkerIntegrationTest {

    /** 테스트용 문제 하나(sum-two). Gradle은 테스트를 judge-worker/ 폴더에서 실행하므로 그 기준 경로다. */
    String PROBLEMS_FIXTURE_DIR = "src/test/resources/problems-fixture";
}
