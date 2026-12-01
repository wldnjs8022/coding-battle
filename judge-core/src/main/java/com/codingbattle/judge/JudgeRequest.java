package com.codingbattle.judge;

import com.codingbattle.common.problem.ProblemDefinition;
import java.util.Objects;

/**
 * 채점 요청 하나. 언어는 지금은 Java 21뿐이고, 클래스 이름은 Main이어야 한다.
 *
 * @param problem    problems/ 폴더에서 읽은 문제. 시간·메모리 제한과 테스트케이스 파일 위치를 담고 있다
 * @param sourceCode 제출한 Main.java 내용
 */
public record JudgeRequest(ProblemDefinition problem, String sourceCode) {

    public JudgeRequest {
        Objects.requireNonNull(problem, "problem");
        Objects.requireNonNull(sourceCode, "sourceCode");
    }
}
