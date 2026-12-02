package com.codingbattle.api.battle;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 1초마다 진행 중인 대결을 훑는 스케줄러. 시간이 흘러서만 맞는 종료 조건은 요청도 채점 결과도 없이 맞으므로 누군가 시계를
 * 보고 있어야 한다.
 * <ul>
 *   <li>종료 시각이 지났다: 채점 중인 제출이 있으면 FINISHING으로 바꾸고 기다린다. 없으면 끝낸다(TIME_UP).</li>
 *   <li>한 사람만 맞혔고 상대의 "지금 맞혀도 받을 점수"가 시간이 흐르며 맞힌 사람의 점수에 닿았다(OPPONENT_CANNOT_WIN).</li>
 * </ul>
 *
 * <p>대결마다 따로 트랜잭션을 열고 그 대결의 행을 잠근 뒤 확인한다({@link BattleReferee#checkInNewTransaction}). 같은
 * 대결을 채점 결과나 기권 요청이 동시에 끝내려 해도 잠금이 줄을 세우고, 대결을 끝내는 조건부 UPDATE는 한 번만 1행을 바꾼다.
 *
 * <p>앞 차례가 끝나고 tick-interval(기본 1초)만큼 쉰 뒤 다시 돈다(fixed delay). 스케줄러 스레드는 아웃박스 릴레이와 함께
 * 쓴다(STOMP 채널은 이 스레드가 아니라 config.WebSocketConfig가 따로 준 스레드 풀에서 돈다). 릴레이가 RabbitMQ의 확인을
 * 기다리느라 스레드를 몇 초 쥐고 있어도 밀리지 않도록 스레드를 둘 둔다(application.yml의
 * spring.task.scheduling.pool.size, config.SchedulingConfig).
 *
 * <p>나중에 해 볼 것(설계 문서): 1초마다 훑는 대신 RabbitMQ 지연 메시지(TTL + DLX)로 "종료 시각에 확인하라"를 예약하고 둘을
 * 비교한다.
 */
@Component
public class BattleTicker {

    private static final Logger log = LoggerFactory.getLogger(BattleTicker.class);

    private final BattleRepository repository;
    private final BattleReferee referee;

    public BattleTicker(BattleRepository repository, BattleReferee referee) {
        this.repository = repository;
        this.referee = referee;
    }

    @Scheduled(fixedDelayString = "${app.battle.tick-interval:1s}")
    public void tick() {
        for (long battleId : repository.findRunningIds()) {
            try {
                referee.checkInNewTransaction(battleId);
            } catch (RuntimeException e) {
                // 한 대결의 실패(예: 데드락으로 롤백됨)가 다른 대결의 확인을 막지 않게 하고, 다음 차례에 다시 확인한다.
                log.warn("Could not check battle {}; trying again on the next tick", battleId, e);
            }
        }
    }
}
