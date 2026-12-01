package com.codingbattle.api.submission;

/**
 * 제출의 채점 상태. PENDING → JUDGING → DONE 순서로 바뀐다. 채점을 시작하지 못한 제출은 PENDING에서 바로 DONE이 된다.
 */
public enum SubmissionStatus {
    /** 저장했고 채점을 기다린다. */
    PENDING,
    /** 채점 스레드가 채점하고 있다. */
    JUDGING,
    /** 채점이 끝났다. verdict와 judgedAt이 채워져 있다. */
    DONE
}
