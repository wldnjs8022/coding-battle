package com.codingbattle.api.problem;

/**
 * 문제 상세. 힌트는 개수(hintCount)만 주고 본문은 내보내지 않는다. 연습 화면은 본문을 한 단계씩
 * GET /api/problems/{slug}/hints/{level}로 읽고(practice.PracticeHintController), 대결은 POST /api/battles/{id}/hints로 연다.
 *
 * <p>본문을 여기에 넣지 않는 것은 대결 화면도 이 응답으로 문제 본문을 그리기 때문이다. 넣으면 대결 중에도 벌점 없이 힌트를
 * 읽을 수 있다. 연습 화면에서 한 단계씩 따로 받게 한 것도 같은 까닭이다. 힌트를 여는 그때마다 대결에 참여 중인지 본다.
 *
 * @param statementMd 문제 본문(마크다운). 화면에서 렌더링한다
 * @param hintCount   이 문제의 글 힌트 수(0, 1, 2). 대결과 같은 수이고, 연습 화면은 이만큼 단계를 열 수 있다
 */
public record ProblemDetailResponse(
        String slug, String title, String statementMd, int timeLimitMs, int memoryMb, int hintCount) {

    public static ProblemDetailResponse from(Problem problem) {
        return new ProblemDetailResponse(
                problem.getSlug(),
                problem.getTitle(),
                problem.getStatementMd(),
                problem.getTimeLimitMs(),
                problem.getMemoryMb(),
                problem.getHints().size());
    }
}
