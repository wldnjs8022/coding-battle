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
