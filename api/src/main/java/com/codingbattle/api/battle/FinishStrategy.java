package com.codingbattle.api.battle;

/**
 * 대결을 끝내는 임계 구역을 지키는 방법(application.yml의 app.battle.finish-strategy). 4단계에서 셋을 나란히 두고 견준다.
 *
 * <p>임계 구역은 진행 중(IN_PROGRESS, FINISHING)인 대결을 읽고, 끝낼지 정하고, FINISHING이나 FINISHED로 쓰는 곳이다. 채점
 * 결과를 반영할 때, 1초마다 도는 확인, 힌트를 연 뒤의 확인, 기권이 여기에 들어온다. 방 만들기, 들어가기, 준비, 제출, 힌트
 * 적기, 나가기는 어느 방법이든 3단계 그대로 대결 행을 먼저 잠근다. 아래 두 방법이 잠그지 않고도 맞는 것은 이 덕분이다.
 * 특히 제출이 대결 행을 잠그고 들어오므로, 끝내려는 쪽이 행을 잡으려 하면 아직 커밋하지 않은 제출을 기다리게 된다.
 *
 * <p>어느 방법이든 끝내기는 3단계의 조건부 UPDATE(진행 중일 때만 FINISHED로)로 한다. 그래서 종료 소식은 한 번, 승자는 하나다.
 * 방법마다 다른 것은 그 UPDATE 앞의 판단(누가 이기는지, 아직 기다려야 하는지)을 어떻게 지키느냐다. 구현은
 * {@link BattleFinisher}의 하위 클래스에 있다.
 */
public enum FinishStrategy {

    /**
     * 비관적 락. 대결 행을 먼저 잠그고(SELECT ... FOR UPDATE) 읽고 정하고 쓴다. 3단계의 방법이고 기본값이다. 같은 대결을 끝내려는
     * 쪽은 모두 잠금 앞에 줄을 서서, 기다리는 동안 DB 연결을 하나씩 쥐고 있다({@link PessimisticFinisher}).
     */
    PESSIMISTIC,

    /**
     * 조건부 UPDATE. 잠그지 않고 읽어 정한다. 쓸 것이 없으면 1초마다 도는 확인은 아무것도 잠그지 않는다. 쓸 것이 있으면(채점
     * 결과는 쓸 것이 없어 보여도) 그 상태 변화의 조건부 UPDATE로 행을 잡고, 잡은 뒤 다시 읽어 정한 것이 맞는지 확인한다. 끝내기는
     * 읽은 상태 그대로일 때만 잡는다({@link ConditionalFinisher}).
     */
    CONDITIONAL,

    /**
     * 낙관적 락. 대결을 version과 함께 읽어 정하고, version이 읽은 값 그대로일 때만 쓴다(채점 결과는 쓸 것이 없어 보여도
     * version을 쓴다). 0행이면 그사이 누가 바꾼 것이라 쉬지 않고 바로 다시 읽고 다시 정한다. 대결에 딸린 것을 바꾸는 쪽이 모두
     * version을 올려야 맞다({@link OptimisticFinisher}, {@link BattleRepository}의 버전 규칙).
     */
    OPTIMISTIC
}
