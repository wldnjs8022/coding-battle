package com.codingbattle.api.problem;

/**
 * 문제 상세. 힌트는 대결에서 연 사람에게만 보여 주므로(POST /api/battles/{id}/hints) 여기서는 내보내지 않는다.
 *
 * @param statementMd 문제 본문(마크다운). 화면에서 렌더링한다
 */
public record ProblemDetailResponse(String slug, String title, String statementMd, int timeLimitMs, int memoryMb) {

    public static ProblemDetailResponse from(Problem problem) {
        return new ProblemDetailResponse(
                problem.getSlug(),
                problem.getTitle(),
                problem.getStatementMd(),
                problem.getTimeLimitMs(),
                problem.getMemoryMb());
    }
}
