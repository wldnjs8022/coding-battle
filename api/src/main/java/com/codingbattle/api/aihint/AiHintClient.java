package com.codingbattle.api.aihint;

/**
 * AI에게 힌트 하나를 묻는다. 실제로는 Claude({@link ClaudeAiHintClient})이고, 테스트는 정해 둔 대로 답하는 가짜로 바꾼다.
 * 그래서 빌드는 진짜 API를 부르지 않는다.
 *
 * <p>몇 초씩 걸리므로 DB 트랜잭션 밖에서, 잠금 없이 불러야 한다(battle.AiHintService).
 */
public interface AiHintClient {

    /**
     * 힌트 하나를 묻고 답을 기다린다.
     *
     * @throws AiHintFailedException 쓸 만한 답을 받지 못했을 때
     */
    AiHintAnswer ask(AiHintQuestion question);
}
