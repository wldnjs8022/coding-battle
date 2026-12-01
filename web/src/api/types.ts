// api 서버와 주고받는 JSON의 모양. 서버 계약이 바뀌면 여기부터 고친다.

export interface User {
  id: number
  nickname: string
}

/** POST /api/auth/login 요청 */
export interface LoginRequest {
  nickname: string
}

/** POST /api/auth/login 응답 */
export interface LoginResponse {
  token: string
  /** 토큰 만료 시각. ISO-8601 UTC 문자열 (예: "2026-12-01T21:00:00Z") */
  expiresAt: string
  user: User
}

/** GET /api/problems 응답의 한 항목 */
export interface ProblemSummary {
  slug: string
  title: string
  timeLimitMs: number
  memoryMb: number
}

/** GET /api/problems/{slug} 응답 */
export interface ProblemDetail extends ProblemSummary {
  /** 문제 본문 (GitHub 스타일 마크다운) */
  statementMd: string
}

/** 제출의 진행 상태. PENDING(저장됨) → JUDGING(채점 중) → DONE(채점 끝) 순서로만 바뀐다. */
export type SubmissionStatus = 'PENDING' | 'JUDGING' | 'DONE'

/** 채점 판정 */
export type Verdict = 'AC' | 'WA' | 'TLE' | 'MLE' | 'RE' | 'CE' | 'SYSTEM_ERROR'

/** POST /api/submissions 요청 */
export interface CreateSubmissionRequest {
  problemSlug: string
  code: string
}

/** POST /api/submissions 응답 (202 Accepted). 서버는 저장만 하고 바로 답하므로 항상 PENDING이다. */
export interface CreateSubmissionResponse {
  id: number
  status: 'PENDING'
}

/** GET /api/submissions?problemSlug= 응답의 한 항목. 코드와 message는 없다. */
export interface SubmissionSummary {
  id: number
  problemSlug: string
  status: SubmissionStatus
  /** DONE이 되기 전에는 null */
  verdict: Verdict | null
  /** 처음 틀린 테스트의 이름 (예: "07"). AC, CE, SYSTEM_ERROR나 채점 전이면 null */
  failedCase: string | null
  /** 돌린 테스트 중 가장 오래 걸린 실행 시간(ms). 채점 전이거나 하나도 돌리지 못했으면(CE 등) null */
  timeMs: number | null
  /** 제출 시각. ISO-8601 UTC 문자열 */
  submittedAt: string
  /** 채점이 끝난 시각. DONE이 되기 전에는 null */
  judgedAt: string | null
}

/** GET /api/submissions/{id} 응답. 제출한 사람만 볼 수 있다. */
export interface Submission extends SubmissionSummary {
  /** 사람에게 보여 줄 설명 (컴파일 에러 내용, 예외 요약 등). 없으면 null */
  message: string | null
  code: string
}

/** 모든 에러 응답 (RFC 9457 problem+json, Spring의 ProblemDetail) */
export interface ErrorResponse {
  type: string
  title: string
  status: number
  /** 사용자에게 그대로 보여 줘도 되는 한국어 문장 */
  detail: string
  instance: string
  /** 에러 종류 (예: INVALID_REQUEST, UNAUTHORIZED, PROBLEM_NOT_FOUND) */
  code: string
}
