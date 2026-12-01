package com.codingbattle.api.submission;

import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 서버가 뜰 때, 이전 서버가 채점을 끝내지 못하고 꺼지면서 남긴 제출(PENDING, JUDGING)을 SYSTEM_ERROR로 끝낸다.
 * 1단계의 채점 대기열은 서버 메모리에만 있어서, 서버가 꺼지면 기다리던 제출과 채점 중이던 제출을 다시 채점할 길이 없다.
 * 2단계에서는 outbox와 큐의 재배달이 이 일을 대신한다(서버가 꺼져도 메시지가 남아 다시 채점된다).
 */
@Component
public class InterruptedSubmissionRecovery {

    private static final Logger log = LoggerFactory.getLogger(InterruptedSubmissionRecovery.class);

    static final String RESTARTED_MESSAGE = "서버가 다시 시작돼 채점이 중단됐어요. 다시 제출해 주세요.";

    /**
     * 이 서버가 뜨기 시작한 시각(이 빈을 만든 시각). 웹 서버는 ApplicationReadyEvent보다 먼저 요청을 받기 시작하므로,
     * 그사이 들어와 이 서버가 채점할 제출까지 끝내 버리지 않도록 이 시각보다 먼저 들어온 제출만 고른다.
     */
    private final Instant startedAt = Instant.now();

    private final SubmissionStatusUpdater statusUpdater;

    public InterruptedSubmissionRecovery(SubmissionStatusUpdater statusUpdater) {
        this.statusUpdater = statusUpdater;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        recover();
    }

    /** 끝낸 제출 수를 돌려준다. */
    public int recover() {
        int recovered = statusUpdater.failUnfinished(startedAt, RESTARTED_MESSAGE, Instant.now());
        log.info("Marked {} interrupted submission(s) as SYSTEM_ERROR", recovered);
        return recovered;
    }
}
