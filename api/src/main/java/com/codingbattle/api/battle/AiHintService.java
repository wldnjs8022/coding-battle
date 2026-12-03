package com.codingbattle.api.battle;

import com.codingbattle.api.aihint.AiHintAnswer;
import com.codingbattle.api.aihint.AiHintFailedException;
import com.codingbattle.api.aihint.AiHintText;
import com.codingbattle.api.support.ApiException;
import com.codingbattle.api.support.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * AI 힌트 요청 하나를 처음부터 끝까지 맡는다(POST /api/battles/{id}/ai-hint). 이 클래스에는 일부러 @Transactional이 없다.
 *
 * <p>왜 트랜잭션 밖인가. 대결을 바꾸는 트랜잭션은 모두 대결 행을 먼저 잠그고 짧게 끝난다(1ms도 안 된다). 1초마다 도는 확인,
 * 채점 결과, 기권, 상대의 제출이 모두 그 행에서 줄을 선다. AI는 답하는 데 몇 초에서 수십 초가 걸린다. 그동안 잠금을 쥐고 있으면
 * 그 대결의 모든 일이 멈추고, 잠금 없이 트랜잭션만 열어 두어도 커넥션 하나를 그만큼 붙잡는다(커넥션 풀은 10개다). 그래서 셋으로
 * 나눈다.
 * <ol>
 *   <li>요청을 적는다({@link BattleService#claimAiHint}, 짧은 트랜잭션). 받을 수 있는지 확인하고 "받는 중"이라고 적은 뒤
 *       AI에게 넘길 것(문제 본문, 글 힌트, 마지막 채점 결과)을 읽어 커밋한다.</li>
 *   <li>AI에게 묻는다. 트랜잭션도, 커넥션도, 잠금도 없다. 기다리는 동안 대결은 그대로 흘러간다(상대가 제출하고, 시간이 다 되고,
 *       기권할 수 있다).</li>
 *   <li>답을 적는다({@link BattleService#recordAiHint}, 짧은 트랜잭션). 대결 행을 다시 잠그고 그사이 바뀐 것을 다시 확인한
 *       뒤 적는다. 대결이 끝났거나 이미 맞혔으면 적지 않는다(벌점 없음).</li>
 * </ol>
 * AI가 실패하면(시간 초과, 네트워크, API 에러, 거절, 쓸 수 없는 답) 받는 중 표시만 지우고({@link BattleService#releaseAiHint},
 * 짧은 트랜잭션) 503(AI_HINT_FAILED)으로 답한다. 아무것도 적지 않았으니 벌점은 없고 다시 누르면 된다.
 *
 * <p>어느 길로 나가든 이 요청이 적은 받는 중 표시는 남기지 않는다. 남으면 그 사람은 표시가 버려진 것으로 보일 때(AI 제한 시간
 * + 30초)까지 AI 힌트를 다시 받을 수 없다. 그래서 답을 적거나 거절된 경우(그 트랜잭션이 이 요청의 표시를 지웠다)가 아니면
 * finally에서 지운다. 다음 요청이 이미 자리를 가져갔으면 그 요청의 표시는 건드리지 않는다. 지우는 트랜잭션마저
 * 실패하면(DB가 내려갔다) 그 표시는 시간이 지나 버려진 것이 된다.
 *
 * <p>BattleService의 메서드는 프록시를 거쳐 저마다의 트랜잭션에서 돈다. 이 클래스 안에서 같은 클래스의 메서드를 부르는
 * 일(자기 호출)은 없다. 이 클래스를 트랜잭션 안에서 부르면 AI를 기다리는 동안 그 트랜잭션이 커넥션을 쥐므로 막는다.
 */
@Service
public class AiHintService {

    private static final Logger log = LoggerFactory.getLogger(AiHintService.class);

    private final BattleService battleService;
    private final AiHintFeature feature;

    public AiHintService(BattleService battleService, AiHintFeature feature) {
        this.battleService = battleService;
        this.feature = feature;
    }

    /**
     * AI 힌트를 받아 적고 돌려준다.
     *
     * @param code 참가자가 편집기에 지금 쓰고 있는 코드. 비어 있어도 된다
     * @throws ApiException 받을 수 없을 때(BattleService#claimAiHint의 순서), AI가 실패했을 때(AI_HINT_FAILED), 답이 온 사이
     *                      대결이 바뀌었을 때(BATTLE_OVER, ALREADY_SOLVED 등)
     */
    public BattleHint request(long userId, long battleId, String code) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("AI hints must be requested outside a transaction; "
                    + "the transaction would hold a connection while the AI answers");
        }
        AiHintClaim claim = battleService.claimAiHint(userId, battleId, code);
        boolean settled = false;
        try {
            String text = ask(claim);
            BattleHint hint = battleService.recordAiHint(claim, text);
            settled = true;
            return hint;
        } catch (AiHintRefusedException e) {
            // recordAiHint가 표시를 지우고 커밋했다(그 예외로는 롤백하지 않는다).
            settled = true;
            throw e;
        } finally {
            if (!settled) {
                release(claim);
            }
        }
    }

    /**
     * AI에게 묻고 답을 다듬는다. 쓸 수 있는 글이 없으면 AI_HINT_FAILED다.
     *
     * <p>묻고 다듬다가 무엇이 터지든 503(AI_HINT_FAILED)이다. 계약이 "AI가 실패하면 503"이라서, 클라이언트의 예상하지 못한
     * 예외도, SDK와 다른 라이브러리의 버전이 맞지 않아 나는 LinkageError(NoClassDefFoundError, ExceptionInInitializerError 등)도
     * 그렇게 답한다. 그대로 두면 500(INTERNAL_ERROR)이 된다. 메모리가 모자라는 것 같은 JVM의 에러(VirtualMachineError)는 잡지
     * 않는다. 어느 쪽이든 받는 중 표시는 {@link #request}의 finally가 지운다.
     */
    private String ask(AiHintClaim claim) {
        String text;
        try {
            // 클라이언트는 늘 있다. 요청을 적을 때(claimAiHint) 켜져 있는지 확인했고, 그 뒤에 테스트의 손잡이로 꺼도 이미 적은
            // 요청은 그대로 묻는다(AiHintFeature#client).
            AiHintAnswer answer = feature.client().ask(claim.question());
            text = AiHintText.clean(answer.text());
        } catch (AiHintFailedException e) {
            // 클라이언트가 까닭을 한 줄로 남겼다.
            throw new ApiException(ErrorCode.AI_HINT_FAILED);
        } catch (RuntimeException e) {
            // 클라이언트가 예상하지 못한 예외를 던졌다. 예외의 메시지에는 무엇이 들었는지 모르므로 종류만 남긴다.
            log.warn("Battle {}: asking the AI hint for user {} failed with {}",
                    claim.battleId(), claim.userId(), e.getClass().getName());
            throw new ApiException(ErrorCode.AI_HINT_FAILED);
        } catch (LinkageError e) {
            // api를 고쳐야 하는 문제다(라이브러리 버전). 다시 눌러도 같으니 무엇이 없는지 알 수 있게 메시지와 스택까지 남긴다.
            // 이 에러의 메시지는 클래스나 메서드의 이름이라 코드나 키가 들어가지 않는다.
            log.error("Battle {}: asking the AI hint for user {} failed with {}",
                    claim.battleId(), claim.userId(), e.toString(), e);
            throw new ApiException(ErrorCode.AI_HINT_FAILED);
        }
        if (text.isEmpty()) {
            log.warn("Battle {}: the AI hint for user {} had nothing left after removing code blocks; not recording it",
                    claim.battleId(), claim.userId());
            throw new ApiException(ErrorCode.AI_HINT_FAILED);
        }
        return text;
    }

    private void release(AiHintClaim claim) {
        try {
            battleService.releaseAiHint(claim);
        } catch (RuntimeException e) {
            // 원래의 실패를 가리지 않도록 삼킨다. 표시는 AI 제한 시간 + 30초가 지나면 버려진 것이 되어 다음 요청이 덮어쓴다.
            log.warn("Battle {}: could not clear the AI hint request of user {}; it expires on its own",
                    claim.battleId(), claim.userId(), e);
        }
    }
}
