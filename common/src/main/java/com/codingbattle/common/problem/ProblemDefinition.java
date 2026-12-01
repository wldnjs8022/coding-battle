package com.codingbattle.common.problem;

import java.util.List;

/**
 * problems/{slug}/ 폴더 하나를 읽은 결과.
 *
 * @param slug         폴더 이름. URL과 DB에서 문제를 가리키는 키
 * @param title        problem.md 앞머리의 title
 * @param statementMd  problem.md 앞머리 아래의 본문(마크다운)
 * @param timeLimitMs  테스트 하나당 실행 시간 제한
 * @param memoryMb     메모리 제한
 * @param hints        hints.md의 "## " 제목마다 하나씩, 순서대로
 * @param testCases    tests/ 폴더의 입력·출력 쌍, 번호순
 * @param testsetHash  테스트케이스 전체의 SHA-256. api와 워커가 같은 버전을 쓰는지 확인하는 데 쓴다
 */
public record ProblemDefinition(
        String slug,
        String title,
        String statementMd,
        int timeLimitMs,
        int memoryMb,
        List<String> hints,
        List<TestCase> testCases,
        String testsetHash) {

    public ProblemDefinition {
        hints = List.copyOf(hints);
        testCases = List.copyOf(testCases);
    }
}
