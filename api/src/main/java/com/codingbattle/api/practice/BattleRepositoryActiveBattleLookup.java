package com.codingbattle.api.practice;

import com.codingbattle.api.battle.BattleRepository;
import com.codingbattle.api.submission.ActiveBattleLookup;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 연습 제출의 잠금(submission.SubmissionService#submit)이 묻는 "참여 중인, 끝나지 않은 대결"에 대결 테이블로 답한다. 방을
 * 만들거나 들어갈 때 ALREADY_IN_BATTLE을 가리는 것, 연습 힌트를 잠그는 것({@link PracticeHintController})과 같은 쿼리
 * ({@link BattleRepository#findActiveBattleIdOf})를 쓴다. 그래서 세 규칙이 "끝나지 않은 대결"을 똑같이 본다.
 *
 * <p>submission 패키지는 battle을 모르게 하려고 물음만 인터페이스({@link ActiveBattleLookup})로 정해 두었다. battle이 이미
 * submission을 쓰기 때문이다. 답을 practice에 둔 것은 이 잠금이 연습 힌트의 잠금과 같은 연습 화면의 규칙이라서다. 연습과
 * 대결을 함께 알아야 하는 일은 이 패키지에 모으고, 이 패키지에는 아무 패키지도 기대지 않는다. 이 클래스를 package-private으로
 * 둔 것도 그래서다. 다른 패키지는 인터페이스로만 받는다.
 */
@Component
class BattleRepositoryActiveBattleLookup implements ActiveBattleLookup {

    private final BattleRepository battleRepository;

    BattleRepositoryActiveBattleLookup(BattleRepository battleRepository) {
        this.battleRepository = battleRepository;
    }

    @Override
    public Optional<Long> activeBattleIdOf(long userId) {
        return battleRepository.findActiveBattleIdOf(userId);
    }
}
