package com.codingbattle.api.battle;

import com.codingbattle.api.aihint.AiHintQuestion;
import java.time.Instant;

/**
 * 받는 중이라고 적어 둔 AI 힌트 요청 하나(BattleService#claimAiHint가 돌려준다). 답을 적을 때와 실패를 적을 때 "표시가 아직 이
 * 요청의 것인지"를 claimedAt으로 확인한다.
 *
 * <p>시각 하나로 요청을 가려도 되는 까닭. 표시가 남아 있는 동안 같은 사람의 다른 요청은 표시를 덮어쓰지 못한다. 덮어쓸 수 있는
 * 것은 버려진 표시뿐인데, 버려졌다고 보려면 지금이 claimedAt + (AI 제한 시간 + 30초) 이후여야 하므로 새 표시의 시각은 늘
 * claimedAt보다 늦다. 또 한 요청은 자기 표시를 한 번만, 마지막 일로 지운다. 그래서 같은 시각의 표시를 남의 것으로 착각할 일이 없다.
 *
 * <p>BattleService의 트랜잭션 메서드(public, 프록시를 거친다)가 주고받으므로 public으로 둔다.
 *
 * @param claimedAt 요청이 시작한 시각. ai_hint_requested_at에 적은 값이다
 * @param question  AI에게 넘길 것(같은 트랜잭션에서 읽었다)
 */
public record AiHintClaim(long battleId, long userId, Instant claimedAt, AiHintQuestion question) {
}
