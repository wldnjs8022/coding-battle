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
  /**
   * 이 문제의 글 힌트 수 (0~2). 힌트의 글은 여기 오지 않는다. 연습 화면은 GET /api/problems/{slug}/hints/{level}로
   * 한 단계씩 받고(PracticeHint), 대결은 POST /api/battles/{id}/hints로 받는다(BattleHint).
   */
  hintCount: number
}

/**
 * GET /api/problems/{slug}/hints/{level} 응답. 연습 화면의 글 힌트 한 단계다. 벌점이 없고 서버는 아무것도 적지 않는다.
 * 끝나지 않은 대결(WAITING, IN_PROGRESS, FINISHING)에 참여하는 동안에는 어느 문제든 409(PRACTICE_HINTS_LOCKED, battleId)다.
 */
export interface PracticeHint {
  /** 1 또는 2 */
  level: number
  /** 마크다운. 문제에 적힌 힌트 그대로다 */
  text: string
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

/**
 * POST /api/submissions 응답 (202 Accepted). 서버는 저장만 하고 바로 답하므로 항상 PENDING이다.
 * 끝나지 않은 대결(WAITING, IN_PROGRESS, FINISHING)에 참여하는 동안에는 어느 문제든 409(PRACTICE_SUBMISSIONS_LOCKED, battleId)이고
 * 서버는 아무것도 저장하지 않는다.
 */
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

// ---------------------------------------------------------------------------------------------------------------
// 3단계: 대결. 시각은 모두 ISO-8601 UTC 문자열이다. 화면의 남은 시간은 브라우저 시계가 아니라 serverNow와 받은 때의
// Date.now() 차이(서버 시계와의 어긋남)를 더해 계산한다.
// ---------------------------------------------------------------------------------------------------------------

/**
 * 대결의 상태. WAITING(방에서 기다림) → IN_PROGRESS(시작 시각 전에는 카운트다운) → FINISHING(시간이 끝났지만 채점 중인
 * 제출을 기다림) → FINISHED 순서로 바뀐다. 시작 전에 누가 나가면 WAITING에서 CANCELLED가 된다.
 */
export type BattleStatus = 'WAITING' | 'IN_PROGRESS' | 'FINISHING' | 'FINISHED' | 'CANCELLED'

/**
 * 대결이 끝난 이유.
 * - BOTH_SOLVED: 둘 다 맞혔다. 점수가 낮은 쪽이 이긴다.
 * - OPPONENT_CANNOT_WIN: 한 명만 맞혔고, 다른 한 명이 지금 맞혀도 그 점수보다 낮아질 수 없다(조기 종료). 맞힌 쪽이
 *   이긴다. 점수가 같아도 먼저 맞힌 쪽이 이기므로 같은 점수가 되는 때에 끝난다. 다른 한 명의 제출이 채점 중이면 그 결과를
 *   기다린다.
 * - TIME_UP: 시간이 다 됐다. 맞힌 쪽이 이기고, 둘 다 못 맞히면 무승부다.
 * - FORFEIT: 한 명이 기권했다. 상대가 이긴다.
 * - CANCELLED: 시작 전에 한 명이 나가 방이 닫혔다. 승자가 없다.
 */
export type FinishReason = 'BOTH_SOLVED' | 'OPPONENT_CANNOT_WIN' | 'TIME_UP' | 'FORFEIT' | 'CANCELLED'

/** 대결 참가자 한 명 */
export interface BattleParticipant {
  userId: number
  nickname: string
  /** 방을 만든 사람이면 true */
  host: boolean
  ready: boolean
  /** 맞히기 전에 낸 틀린 제출(WA, TLE, MLE, RE) 수. CE와 SYSTEM_ERROR는 세지 않는다. */
  wrongCount: number
  /** 연 힌트 수 (0~3). 5단계의 AI 힌트도 센다. */
  hintsUsed: number
  /** AI 힌트를 받았는지. 받았으면 hintsUsed에 1이 들어 있고, 벌점은 글 힌트와 따로 더한다(battleView.ts의 hintPenaltyTotal). */
  aiHintUsed: boolean
  solved: boolean
  /** 점수에 들어간 정답 제출의 제출 시각. 맞히기 전에는 null */
  solvedAt: string | null
  /** 점수(초). 낮을수록 좋다. 맞히기 전에는 null */
  scoreSeconds: number | null
}

/** 내 대결 제출 */
export interface BattleSubmission {
  id: number
  submittedAt: string
  status: SubmissionStatus
  verdict: Verdict | null
  failedCase: string | null
  timeMs: number | null
}

/** 상대의 대결 제출. 판정만 보이고 코드와 실패한 테스트, 실행 시간은 보이지 않는다. */
export interface OpponentSubmission {
  id: number
  submittedAt: string
  status: SubmissionStatus
  verdict: Verdict | null
}

/** 내가 연 힌트. POST /api/battles/{id}/hints와 POST /api/battles/{id}/ai-hint의 응답이기도 하다. */
export interface BattleHint {
  /** 1, 2는 글 힌트, 3은 AI 힌트(battleView.ts의 AI_HINT_LEVEL) */
  level: number
  /** 마크다운. AI 힌트는 코드 블록을 지우고 800자 안으로 줄인 글이다 */
  text: string
  /** 이 힌트를 열어 더해진 벌점(초) */
  penaltySeconds: number
  /** AI가 준 힌트인지 */
  ai: boolean
}

/** 이 대결에 쓰는 규칙 값. 서버 설정(app.battle.*, app.ai-hint.*)에서 온다. */
export interface BattleRules {
  durationSeconds: number
  countdownSeconds: number
  wrongPenaltySeconds: number
  /** 글 힌트 단계마다 더하는 벌점(초). [1단계, 2단계] */
  hintPenaltySeconds: number[]
  /** 이 문제에 있는 글 힌트 수 (최대 2) */
  hintCount: number
  /** AI 힌트를 쓸 수 있는지(app.ai-hint.enabled). false면 AI 힌트 버튼을 그리지 않는다 */
  aiHintEnabled: boolean
  /** AI 힌트의 벌점(초, app.battle.ai-hint-penalty) */
  aiHintPenaltySeconds: number
}

/** 대결이 끝났을 때의 결과. FINISHED와 CANCELLED에서만 있다. */
export interface BattleResult {
  /** 무승부이거나 취소됐으면 null */
  winnerUserId: number | null
  finishReason: FinishReason
  finishedAt: string
}

/** GET /api/battles/{id} 등 대결 API 대부분의 응답. 참가자만 볼 수 있다. */
export interface BattleView {
  id: number
  inviteCode: string
  status: BattleStatus
  problem: ProblemSummary
  /** 시작 시각. 둘 다 준비하기 전(WAITING, CANCELLED)에는 null */
  startsAt: string | null
  endsAt: string | null
  /** 이 응답을 만든 때의 서버 시각 */
  serverNow: string
  rules: BattleRules
  me: BattleParticipant
  /** 상대가 들어오기 전에는 null */
  opponent: BattleParticipant | null
  /** 오래된 것부터 */
  mySubmissions: BattleSubmission[]
  /** 오래된 것부터 */
  opponentSubmissions: OpponentSubmission[]
  /** 내가 연 힌트, 단계 순서. AI 힌트가 있으면 맨 뒤다. 상대가 연 힌트의 글은 오지 않는다 */
  myHints: BattleHint[]
  /**
   * 내 AI 힌트 요청이 답을 기다리는 중이면 서버가 그 요청을 받은 시각. 아니면 null. 새로고침한 화면이 "받는 중"과 지난 초를
   * 보여 주는 데 쓴다. 상대에게는 오지 않는다. 시작하고 AI 제한 시간 + 30초가 지난 요청은 버려진 것으로 보고 null이다.
   */
  aiHintRequestedAt: string | null
  result: BattleResult | null
}

/** POST /api/battles 요청. problemSlug가 null이면 서버가 문제를 무작위로 고른다. */
export interface CreateBattleRequest {
  problemSlug: string | null
}

/** POST /api/battles/join 요청. 초대 코드는 대소문자를 가리지 않는다. */
export interface JoinBattleRequest {
  inviteCode: string
}

/** POST /api/battles/{id}/submissions 요청. 응답은 연습 제출과 같은 CreateSubmissionResponse(202)다. */
export interface CreateBattleSubmissionRequest {
  code: string
}

/**
 * POST /api/battles/{id}/ai-hint 요청(5단계). 편집기의 지금 코드를 보낸다. 빈 문자열도 되고, 제출처럼 UTF-8로 64KB까지다.
 * 응답은 BattleHint(level 3, ai: true)이고, AI가 답할 때까지(보통 몇 초, 길면 서버의 app.ai-hint.timeout까지) 오지 않는다.
 */
export interface AiHintRequest {
  code: string
}

/** WebSocket(STOMP)으로 오는 대결 소식. /topic/battles/{id}로 오고, SUBMISSION_RESULT만 /user/queue/submissions로 온다. */
export type BattleEvent =
  | { type: 'PLAYER_JOINED'; battleId: number; userId: number; nickname: string }
  | { type: 'PLAYER_READY'; battleId: number; userId: number }
  | { type: 'BATTLE_STARTED'; battleId: number; startsAt: string; endsAt: string; serverNow: string; problemSlug: string }
  | {
      type: 'OPPONENT_SUBMITTED'
      battleId: number
      /** 낸 사람. 토픽으로 가므로 내가 낸 제출도 온다. */
      userId: number
      submissionId: number
      submittedAt: string
      /** 저장될 때 한 번(PENDING), 채점이 끝나면 한 번 더(DONE) 온다. */
      status: SubmissionStatus
      verdict: Verdict | null
    }
  /**
   * 누가 힌트를 열었다. level 3은 AI 힌트이고, 답을 받아 적은 뒤에 한 번만 온다(요청했을 때나 실패했을 때는 오지 않는다).
   * 힌트의 글은 어느 소식에도 없다.
   */
  | { type: 'HINT_USED'; battleId: number; userId: number; level: number }
  | {
      type: 'SUBMISSION_RESULT'
      battleId: number
      submissionId: number
      status: 'DONE'
      verdict: Verdict
      failedCase: string | null
      timeMs: number | null
      message: string | null
    }
  | {
      type: 'BATTLE_FINISHED'
      battleId: number
      status: 'FINISHED' | 'CANCELLED'
      winnerUserId: number | null
      finishReason: FinishReason
      participants: BattleParticipant[]
    }
