package com.codingbattle.api.battle;

/** 대결이 끝난 이유. 이름이 battles.finish_reason 열과 JSON에 그대로 들어간다. 정하는 규칙은 {@link FinishRules}에 있다. */
public enum FinishReason {
    /**
     * 둘 다 맞혔다. 점수가 낮은 쪽이 이기고, 점수가 같으면 먼저 맞힌 쪽이 이긴다. 맞힌 시각까지 같으면 무승부다. 정답 제출이
     * 시간 안에 들어왔다면 채점이 시간이 끝난 뒤에 끝나도 이 이유다.
     */
    BOTH_SOLVED,
    /** 한 사람만 맞혔고, 상대가 지금 바로 맞혀도 그 점수보다 낮아질 수 없다(조기 종료). 맞힌 쪽이 이긴다. */
    OPPONENT_CANNOT_WIN,
    /** 시간이 다 됐다. 한 사람만 맞혔으면 그 사람이 이기고, 둘 다 못 맞혔으면 무승부다. */
    TIME_UP,
    /** 진행 중에 한 사람이 기권했다. 상대가 이긴다. */
    FORFEIT,
    /** 시작하기 전에 한 사람이 나가 방이 닫혔다. 승자가 없다. */
    CANCELLED
}
