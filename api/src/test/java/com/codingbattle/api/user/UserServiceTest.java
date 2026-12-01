package com.codingbattle.api.user;

import static org.assertj.core.api.Assertions.assertThat;

import com.codingbattle.api.IntegrationTest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

@IntegrationTest
class UserServiceTest {

    // HikariCP 커넥션 풀의 기본 크기(10)를 넘지 않게 한다. 스레드마다 커넥션을 한 번에 하나만 쓴다.
    private static final int THREADS = 10;

    @Autowired
    UserService userService;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void concurrentFirstLoginsWithTheSameNewNicknameCreateOneUser() throws Exception {
        String nickname = "race_nick";
        CyclicBarrier startLine = new CyclicBarrier(THREADS);
        ExecutorService executor = Executors.newFixedThreadPool(THREADS);
        Set<Long> ids = new HashSet<>();
        try {
            List<Future<Long>> futures = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                futures.add(executor.submit(() -> {
                    startLine.await(); // 모든 스레드가 준비되면 한꺼번에 출발한다
                    return userService.findOrCreate(nickname).getId();
                }));
            }
            for (Future<Long> future : futures) {
                ids.add(future.get(30, TimeUnit.SECONDS)); // 한 스레드라도 예외가 났다면 여기서 테스트가 실패한다
            }
        } finally {
            executor.shutdownNow();
        }

        assertThat(ids).hasSize(1);
        assertThat(countUsers(nickname)).isEqualTo(1);
    }

    private int countUsers(String nickname) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM users WHERE nickname = ?", Integer.class, nickname);
        return count == null ? 0 : count;
    }
}
