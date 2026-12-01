package com.codingbattle.api.problem;

/** 문제 목록의 한 줄. 본문은 상세 조회에서만 준다. */
public record ProblemSummaryResponse(String slug, String title, int timeLimitMs, int memoryMb) {

    public static ProblemSummaryResponse from(Problem problem) {
        return new ProblemSummaryResponse(
                problem.getSlug(),
                problem.getTitle(),
                problem.getTimeLimitMs(),
                problem.getMemoryMb());
    }
}
