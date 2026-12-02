package com.codingbattle.judge;

import com.codingbattle.common.judge.Verdict;

/**
 * 제출 하나를 채점한다. 구현은 여러 스레드에서 동시에 불러도 안전해야 한다.
 *
 * <p>채점이 끝날 때까지(최대 수십 초) 호출한 스레드를 붙잡는다. 채점기 쪽 문제는 예외 대신
 * {@link Verdict#SYSTEM_ERROR} 결과로 돌려준다.
 */
public interface Judge {

    JudgeResult judge(JudgeRequest request);
}
