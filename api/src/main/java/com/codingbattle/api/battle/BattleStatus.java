package com.codingbattle.api.battle;

/**
 * 대결의 상태. WAITING → IN_PROGRESS → (FINISHING) → FINISHED 순서로만 바뀐다. 시작하기 전에 누가 나가면 WAITING →
 * CANCELLED가 된다. 이름이 battles.status 열과 JSON에 그대로 들어간다.
 */
public enum BattleStatus {
    /** 방을 만들었고, 상대를 기다리거나 둘 다 준비하기를 기다린다. */
    WAITING,
    /** 둘 다 준비했다. 시작 시각(startsAt) 전에는 카운트다운이고, 그 뒤로 종료 시각(endsAt)까지 제출할 수 있다. */
    IN_PROGRESS,
    /** 시간이 끝났지만 아직 채점 중인 제출이 있다. 그 결과가 모두 나오면 FINISHED가 된다. 더 제출할 수는 없다. */
    FINISHING,
    /** 끝났다. 승자(없으면 무승부)와 끝난 이유가 정해졌다. */
    FINISHED,
    /** 시작하기 전에 한 사람이 나가 방이 닫혔다. */
    CANCELLED;

    /** 아직 끝나지 않은 대결인지. 한 사람은 이런 대결에 하나만 들어갈 수 있다. */
    public boolean isActive() {
        return this == WAITING || this == IN_PROGRESS || this == FINISHING;
    }

    /** 시작한 뒤 아직 끝나지 않았는지. 스케줄러와 채점 결과가 종료 조건을 확인하는 대결이다. */
    public boolean isRunning() {
        return this == IN_PROGRESS || this == FINISHING;
    }
}
