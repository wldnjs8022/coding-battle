package com.codingbattle.common.judge;

/**
 * 채점 결과. 테스트케이스를 번호순으로 돌리다가 처음 실패한 케이스의 판정이 전체 판정이 된다.
 *
 * <p>채점기(judge-core)가 내고, 워커가 결과 메시지({@link JudgeResultMessage})에 담아 api로 보낸다. 그래서 둘이 함께 쓰는
 * common에 둔다.
 */
public enum Verdict {
    /** 모든 테스트케이스를 맞혔다. */
    AC,
    /** 출력이 기대 출력과 다르다. 출력이 너무 많아 잘린 경우도 여기에 들어간다. */
    WA,
    /** 테스트 하나의 실행 시간이 제한을 넘었다. */
    TLE,
    /** 메모리 제한을 넘었다. */
    MLE,
    /** 실행 중 예외가 났거나 종료 코드가 0이 아니다. */
    RE,
    /** 컴파일에 실패했다. */
    CE,
    /** 채점기 쪽 문제(Docker가 꺼져 있음, 이미지 없음 등). 제출한 코드의 잘못이 아니다. */
    SYSTEM_ERROR
}
