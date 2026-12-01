package com.codingbattle.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.codingbattle.api.user.UserService;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * DB의 DATETIME 열에는 시각을 UTC로 저장한다. 테스트 JVM의 시간대는 build.gradle에서 한국(+9시간)으로 고정했으므로,
 * 어딘가에서 JVM 시간대로 바꿔 저장하면 9시간 어긋나서 여기서 실패한다.
 */
@IntegrationTest
class UtcStorageTest {

    @Autowired
    UserService userService;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void testsRunOutsideUtc() {
        // JVM 시간대가 UTC였다면 아래 두 테스트는 버그가 있어도 통과한다. build.gradle의 설정이 빠지지 않았는지 본다.
        assertThat(ZoneId.systemDefault()).isEqualTo(ZoneId.of("Asia/Seoul"));
    }

    @Test
    void instantSavedByHibernateIsUtc() {
        userService.findOrCreate("utc_check");

        // 저장된 created_at과 MySQL이 아는 현재 UTC 시각의 차이(초). 막으려는 버그는 9시간(32400초) 차이라서,
        // JVM과 MySQL 컨테이너의 시계가 조금 달라도 실패하지 않게 10분까지는 허용한다.
        Long secondsBehindUtcNow = jdbcTemplate.queryForObject(
                "SELECT TIMESTAMPDIFF(SECOND, created_at, UTC_TIMESTAMP(6)) FROM users WHERE nickname = ?",
                Long.class, "utc_check");
        assertThat(secondsBehindUtcNow).isBetween(-600L, 600L);
    }

    @Test
    void instantPassedToJdbcTemplateIsUtc() {
        // JdbcTemplate은 Instant를 JDBC 드라이버에 그대로 넘긴다. 드라이버의 connectionTimeZone(application.yml)이
        // UTC가 아니면 한국 시각인 "09:00"으로 바뀐다.
        String stored = jdbcTemplate.queryForObject(
                "SELECT DATE_FORMAT(CAST(? AS DATETIME), '%Y-%m-%d %H:%i:%s')",
                String.class, Instant.parse("2026-12-01T00:00:00Z"));
        assertThat(stored).isEqualTo("2026-12-01 00:00:00");
    }
}
