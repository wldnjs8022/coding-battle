package com.codingbattle.api.submission;

import com.codingbattle.common.judge.JudgeResultMessage;
import com.codingbattle.common.judge.Verdict;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 채점 소식을 제출에 반영한다. 워커가 보낸 소식은 {@link JudgeResultListener}가, 여러 번 배달해도 끝나지 않아 DLQ로 간
 * 채점 요청은 {@link JudgeRequestDeadLetterListener}가 큐에서 받아 여기로 넘긴다.
 */
@Service
public class JudgeResultService {

    private static final Logger log = LoggerFactory.getLogger(JudgeResultService.class);

    static final String GAVE_UP_MESSAGE = "채점을 여러 번 시도했지만 끝내지 못했어요. 다시 제출해 주세요.";

    private final SubmissionStatusUpdater statusUpdater;
    private final ApplicationEventPublisher eventPublisher;

    public JudgeResultService(SubmissionStatusUpdater statusUpdater, ApplicationEventPublisher eventPublisher) {
        this.statusUpdater = statusUpdater;
        this.eventPublisher = eventPublisher;
    }

    /**
     * 워커가 보낸 채점 소식 하나를 반영한다. 같은 소식을 여러 번 받아도, JUDGING과 DONE이 뒤바뀌어 와도 결과는 같다.
     *
     * <p>DONE을 처음 반영할 때만 {@link SubmissionJudgedEvent}를 낸다. 결과를 쓰는 UPDATE와 이벤트를 한 트랜잭션에 묶는다.
     * 이벤트를 받은 쪽(3단계의 점수 계산)이 실패하면 결과도 함께 롤백되고, 예외를 받은 리스너 컨테이너가 메시지를 큐로
     * 돌려보낸다. 다시 배달되면 UPDATE가 다시 1행을 바꾸므로 이벤트도 다시 난다. 트랜잭션을 나누면 결과만 커밋되고
     * 점수 계산은 빠진 채로, 다시 배달된 결과는 "이미 반영된 중복"으로 버려진다.
     */
    @Transactional
    public void apply(JudgeResultMessage result) {
        switch (result.status()) {
            case JUDGING -> startJudging(result.submissionId());
            case DONE -> finish(result);
        }
    }

    /**
     * 채점 요청이 배달 한도를 넘어 DLQ로 갔다. 아직 끝나지 않은 제출이면 SYSTEM_ERROR로 끝내고 {@link SubmissionJudgedEvent}를
     * 낸다. 3단계의 대결도 이 제출이 끝났다는 것을 알아야 하기 때문이다.
     */
    @Transactional
    public void giveUp(long submissionId) {
        finish(JudgeResultMessage.done(submissionId, Verdict.SYSTEM_ERROR, null, null, GAVE_UP_MESSAGE));
    }

    private void startJudging(long submissionId) {
        if (!statusUpdater.startJudging(submissionId)) {
            // 이미 JUDGING이거나(같은 소식이 또 왔다, 워커가 다시 채점을 시작했다) DONE이다(DONE이 먼저 왔다).
            log.debug("Submission {} is not pending; ignoring JUDGING", submissionId);
        }
    }

    private void finish(JudgeResultMessage result) {
        if (statusUpdater.finish(result, Instant.now())) {
            eventPublisher.publishEvent(new SubmissionJudgedEvent(result.submissionId(), result.verdict()));
            log.info("Judged submission {}: {}", result.submissionId(), result.verdict());
        } else {
            // 이미 DONE이다. 같은 결과가 또 왔거나(워커가 결과를 보낸 뒤 ack하기 전에 죽어서 다시 채점했다), DLQ 처리로
            // 끝낸 뒤에 늦게 온 결과다. 처음 반영한 결과를 그대로 둔다. (없는 제출에 대한 결과도 0행이라 여기로 온다.
            // 그렇다고 DB만 지우고 RabbitMQ는 그대로 두면 안전하지 않다. 제출 번호가 1부터 다시 매겨져서, 큐에 남아 있던
            // 옛 요청과 결과가 같은 번호의 새 제출에 반영될 수 있다. DB를 지울 때는 RabbitMQ의 큐도 함께 비운다.)
            log.info("Submission {} is already done (or does not exist); dropping a duplicate or late {} result",
                    result.submissionId(), result.verdict());
        }
    }
}
