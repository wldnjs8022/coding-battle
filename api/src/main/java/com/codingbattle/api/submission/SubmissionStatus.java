package com.codingbattle.api.submission;

/**
 * 제출의 채점 상태. PENDING → JUDGING → DONE 순서로 바뀐다. DONE 소식이 JUDGING보다 먼저 오면(또는 JUDGING이 오지 않으면)
 * PENDING에서 바로 DONE이 된다.
 */
public enum SubmissionStatus {
    /** 저장했고 채점을 기다린다. */
    PENDING,
    /** 워커가 채점을 시작했다고 알려 왔다. */
    JUDGING,
    /** 채점이 끝났다. verdict와 judgedAt이 채워져 있다. */
    DONE
}
