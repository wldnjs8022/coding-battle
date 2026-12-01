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
 * 애플리케이션 전체를 실제 MySQL(Testcontainers)과 함께 띄우는 테스트에 붙인다.
 *
 * <p>이 애너테이션을 붙인 테스트는 모두 설정이 같아서 Spring이 컨텍스트를 한 번만 만들어 재사용하고,
 * MySQL 컨테이너도 하나만 뜬다(진짜 채점기를 쓰는 RealJudgeEndToEndTest는 설정이 달라 따로 하나 더 띄운다).
 * 그 대신 테스트끼리 DB를 함께 쓰므로 닉네임 같은 데이터는 테스트마다 다르게 쓴다.
 * 문제는 실제 problems/ 대신 고정된 테스트용 폴더에서 읽는다. 실제 문제를 고치거나 추가해도 테스트 결과가
 * 흔들리지 않게 하려는 것이다.
 *
 * <p>테스트 대부분은 서버 없이 요청을 흉내 내는 MockMvc를 쓴다. MockMvc가 흉내 내지 못하는 서블릿 컨테이너의
 * 동작(예: 에러를 /error로 다시 보내기)은 실제 HTTP로 확인해야 해서, 임의의 빈 포트에 실제 서버도 띄운다.
 *
 * <p>채점은 Docker 대신 {@link FakeJudge}가 한다. 테스트가 결과를 정해 두거나 채점을 잠시 붙잡아 둘 수 있다.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = "app.problems.dir=" + IntegrationTest.PROBLEMS_FIXTURE_DIR)
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, FakeJudgeConfiguration.class})
public @interface IntegrationTest {

    /** 테스트용 문제 두 개(max-number, sum-two). Gradle은 테스트를 api/ 폴더에서 실행하므로 그 기준 경로다. */
    String PROBLEMS_FIXTURE_DIR = "src/test/resources/problems-fixture";
}
