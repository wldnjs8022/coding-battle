package com.codingbattle.api.submission;

import java.util.Optional;

/**
 * 사용자가 참여 중인, 아직 끝나지 않은 대결(WAITING, IN_PROGRESS, FINISHING)이 있는지 묻는다. 연습 제출
 * ({@link SubmissionService#submit})이 대결에 참여하는 동안의 제출을 거절하려고 쓴다.
 *
 * <p>인터페이스로 둔 것은 이 패키지가 대결(battle 패키지)을 모르게 하려는 것이다. battle은 이미 submission을 쓴다(대결 제출을
 * {@link SubmissionService#saveAndRequestJudging}으로 저장한다). 여기서 battle을 import하면 두 패키지가 서로 기댄다. 그래서
 * 묻는 쪽인 이 패키지는 물음만 정하고, 답은 practice 패키지의 BattleRepositoryActiveBattleLookup이 한다
 * (battle.BattleRepository#findActiveBattleIdOf에 그대로 맡긴다). practice는 submission과 battle을 모두 써도 된다. 아무
 * 패키지도 practice에 기대지 않기 때문이다.
 */
public interface ActiveBattleLookup {

    /** userId가 참여 중인, 아직 끝나지 않은 대결의 id. 없으면 빈 값이다. */
    Optional<Long> activeBattleIdOf(long userId);
}
