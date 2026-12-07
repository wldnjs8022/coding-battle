import { apiFetch, type ApiError } from './client.ts'
import type {
  AiHintRequest,
  BattleHint,
  BattleView,
  CreateBattleRequest,
  CreateBattleSubmissionRequest,
  CreateSubmissionResponse,
  JoinBattleRequest,
} from './types.ts'

// 3단계 대결 API(/api/battles). 상태를 바꾸는 일은 모두 여기 REST로 하고, WebSocket(STOMP)으로는 소식만 받는다
// (battle/battleSocket.ts).

/** 방을 만든다. problemSlug가 null이면 서버가 문제를 무작위로 고른다. */
export function createBattle(problemSlug: string | null): Promise<BattleView> {
  const body: CreateBattleRequest = { problemSlug }
  return apiFetch<BattleView>('/api/battles', { method: 'POST', body })
}

/** 초대 코드로 방에 들어간다. 이미 그 방의 참가자면 서버가 그대로 200으로 답한다. */
export function joinBattle(inviteCode: string): Promise<BattleView> {
  const body: JoinBattleRequest = { inviteCode }
  return apiFetch<BattleView>('/api/battles/join', { method: 'POST', body })
}

/** 대결 하나를 지금 상태 그대로 가져온다. 참가자가 아니면 404(BATTLE_NOT_FOUND)다. */
export function getBattle(id: number, signal?: AbortSignal): Promise<BattleView> {
  return apiFetch<BattleView>(`/api/battles/${id}`, { signal })
}

/** 준비한다. 둘 다 준비하면 서버가 시작 시각을 정하고, 응답의 상태가 IN_PROGRESS가 된다. */
export function readyBattle(id: number): Promise<BattleView> {
  return apiFetch<BattleView>(`/api/battles/${id}/ready`, { method: 'POST' })
}

/** 대결 중에 코드를 낸다. 연습 제출처럼 저장만 하고 바로 답한다(202, PENDING). 결과는 WebSocket으로 온다. */
export function submitBattleCode(id: number, code: string): Promise<CreateSubmissionResponse> {
  const body: CreateBattleSubmissionRequest = { code }
  return apiFetch<CreateSubmissionResponse>(`/api/battles/${id}/submissions`, { method: 'POST', body })
}

/** 다음 단계 글 힌트를 연다. 연 힌트의 벌점이 점수에 더해진다. */
export function openBattleHint(id: number): Promise<BattleHint> {
  return apiFetch<BattleHint>(`/api/battles/${id}/hints`, { method: 'POST' })
}

/**
 * 5단계의 AI 힌트를 받는다. 글 힌트를 모두 연 뒤에 한 번 받을 수 있고, 편집기의 지금 코드를 함께 보낸다.
 * 서버는 AI가 답할 때까지(보통 몇 초, 길면 app.ai-hint.timeout까지) 답하지 않는다. 브라우저의 fetch와 개발 서버의 프록시에는
 * 그보다 짧은 제한 시간이 없어서 그대로 기다린다. 벌점은 답을 받아 적은 때 더해진다. AI가 실패하면 503(AI_HINT_FAILED)이고
 * 벌점은 없다.
 */
export function requestBattleAiHint(id: number, code: string): Promise<BattleHint> {
  const body: AiHintRequest = { code }
  return apiFetch<BattleHint>(`/api/battles/${id}/ai-hint`, { method: 'POST', body })
}

/**
 * 시작 전의 방에서 나간다. 방이 닫힌다(CANCELLED, 승자 없음). 그사이 상대가 준비해 대결이 시작됐으면 서버가 409로
 * 거절하고 아무것도 바꾸지 않는다. 나가려던 사람이 모르는 사이에 시작된 대결이 기권패로 끝나지 않게, 기권과 요청을
 * 나눴다.
 */
export function leaveBattle(id: number): Promise<BattleView> {
  return apiFetch<BattleView>(`/api/battles/${id}/leave`, { method: 'POST' })
}

/** 대결 중에 기권한다(FINISHED, 상대가 이긴다). 대결 화면의 "기권" 버튼이 쓴다. 대기 화면의 "나가기"는 leaveBattle이다. */
export function forfeitBattle(id: number): Promise<BattleView> {
  return apiFetch<BattleView>(`/api/battles/${id}/forfeit`, { method: 'POST' })
}

/**
 * 끝나지 않은 대결에 참여 중이라서 거절된 에러면 그 대결의 id를 돌려준다. 아니면 null. 세 에러 모두 id를 battleId로 함께 보낸다.
 * - ALREADY_IN_BATTLE: 한 사람은 끝나지 않은 대결에 하나만 들어갈 수 있어서, 방을 만들거나 들어갈 때 날 수 있다.
 * - PRACTICE_HINTS_LOCKED: 대결에 참여하는 동안에는 연습 화면의 글 힌트를 열 수 없다(getPracticeHint).
 * - PRACTICE_SUBMISSIONS_LOCKED: 대결에 참여하는 동안에는 연습 화면에서 제출할 수 없다(createSubmission).
 */
export function activeBattleIdOf(error: ApiError): number | null {
  const battleId = error.extensions.battleId
  const inBattle =
    error.code === 'ALREADY_IN_BATTLE' ||
    error.code === 'PRACTICE_HINTS_LOCKED' ||
    error.code === 'PRACTICE_SUBMISSIONS_LOCKED'
  return inBattle && typeof battleId === 'number' ? battleId : null
}
