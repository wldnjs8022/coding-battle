import type {
  BattleEvent,
  BattleHint,
  BattleParticipant,
  BattleRules,
  BattleStatus,
  BattleSubmission,
  BattleView,
  OpponentSubmission,
  SubmissionStatus,
  Verdict,
} from '../api/types.ts'

// 대결 화면이 들고 있는 BattleView를 고치는 순수 함수들. React와 네트워크를 모른다.
//
// 화면은 같은 대결의 소식을 두 길로 받는다. GET /api/battles/{id}의 응답(스냅숏)과 WebSocket 소식(이벤트)이다.
// 둘은 도착 순서가 보장되지 않는다. 새로고침 요청이 겹치면 먼저 보낸 GET의 응답이 나중에 올 수 있고, 이벤트가 응답보다
// 먼저 올 수도 있다. 그래서 무엇이 먼저 오든 같은 결과가 되도록, 뷰의 값은 모두 "앞으로만" 가게 합친다.
// 서버에서도 이 값들은 앞으로만 가기 때문이다.
// - 대결 상태: WAITING → IN_PROGRESS → FINISHING → FINISHED(또는 WAITING → CANCELLED). 뒤로 가지 않는다.
// - 제출 상태: PENDING → JUDGING → DONE. 판정, 실패한 테스트, 실행 시간은 DONE이 될 때 한 번 정해진다.
// - 참가자: 준비, 맞힘, AI 힌트를 받음은 false → true로만. 틀린 수와 연 힌트 수는 늘기만 한다(틀린 수는 맞힐 때까지
//   앞에서부터 세므로 채점이 끝날수록 늘고, 맞힌 뒤에는 그대로다). 맞힌 시각과 점수는 맞힐 때 한 번 정해진다.
// - 제출 목록, 연 힌트, 결과는 생기기만 하고 사라지지 않는다.
// 그래서 늦게 온 옛 스냅숏이나 이미 반영한 이벤트를 다시 합쳐도 뷰가 뒤로 가지 않는다.
//
// 하나만 다르다. 내 AI 힌트 요청이 답을 기다리는 중인지(aiHintRequestedAt, 5단계)는 앞으로만 가지 않는다. 기다리다
// 실패하면 비고, 다시 누르면 다시 생긴다. 그래서 이 값은 더 늦게 만든 스냅숏(serverNow가 늦은 쪽)의 것을 쓴다. 다만 AI
// 힌트를 받았으면 기다리는 중일 수 없으므로 늘 null로 둔다.

const BATTLE_STATUS_ORDER: Record<BattleStatus, number> = {
  WAITING: 0,
  IN_PROGRESS: 1,
  FINISHING: 2,
  FINISHED: 3,
  CANCELLED: 3,
}

const SUBMISSION_STATUS_ORDER: Record<SubmissionStatus, number> = {
  PENDING: 0,
  JUDGING: 1,
  DONE: 2,
}

/** 끝난 대결(더 바뀌지 않는다)이면 true */
export function isOver(status: BattleStatus): boolean {
  return status === 'FINISHED' || status === 'CANCELLED'
}

function laterStatus(a: BattleStatus, b: BattleStatus): BattleStatus {
  return BATTLE_STATUS_ORDER[b] > BATTLE_STATUS_ORDER[a] ? b : a
}

function laterSubmissionStatus(a: SubmissionStatus, b: SubmissionStatus): SubmissionStatus {
  return SUBMISSION_STATUS_ORDER[b] > SUBMISSION_STATUS_ORDER[a] ? b : a
}

/** 서버와 같은 순서(제출 시각, 같으면 id)로 오래된 것부터 놓는다. */
function bySubmittedAt(a: { id: number; submittedAt: string }, b: { id: number; submittedAt: string }): number {
  return Date.parse(a.submittedAt) - Date.parse(b.submittedAt) || a.id - b.id
}

/** id가 같은 항목은 merge로 합치고, 나머지는 모두 모아 제출 순서대로 놓는다. */
function mergeById<T extends { id: number; submittedAt: string }>(
  current: readonly T[],
  incoming: readonly T[],
  merge: (older: T, newer: T) => T,
): T[] {
  const byId = new Map<number, T>()
  for (const item of current) {
    byId.set(item.id, item)
  }
  for (const item of incoming) {
    const existing = byId.get(item.id)
    byId.set(item.id, existing === undefined ? item : merge(existing, item))
  }
  return [...byId.values()].sort(bySubmittedAt)
}

// 판정과 실패한 테스트, 실행 시간은 채점이 끝나기 전에는 null이고 끝나면 한 번 정해지므로, 어느 쪽이든 아는 값을 쓴다.
function mergeMySubmission(a: BattleSubmission, b: BattleSubmission): BattleSubmission {
  return {
    ...b,
    status: laterSubmissionStatus(a.status, b.status),
    verdict: b.verdict ?? a.verdict,
    failedCase: b.failedCase ?? a.failedCase,
    timeMs: b.timeMs ?? a.timeMs,
  }
}

function mergeOpponentSubmission(a: OpponentSubmission, b: OpponentSubmission): OpponentSubmission {
  return { ...b, status: laterSubmissionStatus(a.status, b.status), verdict: b.verdict ?? a.verdict }
}

function mergeParticipant(a: BattleParticipant, b: BattleParticipant): BattleParticipant {
  return {
    ...b,
    ready: a.ready || b.ready,
    wrongCount: Math.max(a.wrongCount, b.wrongCount),
    hintsUsed: Math.max(a.hintsUsed, b.hintsUsed),
    aiHintUsed: a.aiHintUsed || b.aiHintUsed,
    solved: a.solved || b.solved,
    solvedAt: b.solvedAt ?? a.solvedAt,
    scoreSeconds: b.scoreSeconds ?? a.scoreSeconds,
  }
}

function mergeOpponent(a: BattleParticipant | null, b: BattleParticipant | null): BattleParticipant | null {
  if (a === null || b === null || a.userId !== b.userId) {
    return b ?? a
  }
  return mergeParticipant(a, b)
}

function mergeHints(current: readonly BattleHint[], incoming: readonly BattleHint[]): BattleHint[] {
  const byLevel = new Map<number, BattleHint>()
  for (const hint of [...current, ...incoming]) {
    byLevel.set(hint.level, hint)
  }
  return [...byLevel.values()].sort((a, b) => a.level - b.level)
}

/**
 * AI 힌트의 단계. 서버의 HintOpenings.AI_LEVEL(글 힌트 단계 수 2 + 1)과 같다. HINT_USED 소식과 BattleHint의 level이 이
 * 값이면 AI 힌트다.
 */
export const AI_HINT_LEVEL = 3

/** 내가 받은 AI 힌트. 아직 없으면 null */
export function myAiHint(view: BattleView): BattleHint | null {
  return view.myHints.find((hint) => hint.ai) ?? null
}

/** 내가 연 글 힌트. 단계 순서 */
export function myWrittenHints(view: BattleView): BattleHint[] {
  return view.myHints.filter((hint) => !hint.ai)
}

/**
 * AI 힌트를 받은 참가자. AI 힌트는 글 힌트를 모두 연 뒤에만 받으므로 연 힌트 수는 이 문제의 글 힌트 수 + 1이다.
 * 단계(3)를 그대로 수로 쓰지 않는 것은 글 힌트가 둘보다 적은 문제도 있을 수 있어서다(서버의 HintOpenings).
 */
function withAiHint(participant: BattleParticipant, rules: BattleRules): BattleParticipant {
  return { ...participant, aiHintUsed: true, hintsUsed: Math.max(participant.hintsUsed, rules.hintCount + 1) }
}

/** incoming이 current보다 먼저 만든 스냅숏이 아니면 true. serverNow를 읽지 못하면 받은 것을 새것으로 본다. */
function isNotOlder(incoming: BattleView, current: BattleView): boolean {
  return !(Date.parse(incoming.serverNow) < Date.parse(current.serverNow))
}

/**
 * 서버에서 받은 뷰(GET 응답, 준비·나가기·기권의 응답)를 지금 뷰에 합친다. 늦게 도착한 옛 응답이어도 뷰가 뒤로 가지 않는다.
 * 다른 대결의 뷰면 받은 것을 그대로 쓴다.
 */
export function mergeView(current: BattleView | null, incoming: BattleView): BattleView {
  if (current === null || current.id !== incoming.id) {
    return incoming
  }
  const newer = isNotOlder(incoming, current) ? incoming : current
  const me = mergeParticipant(current.me, incoming.me)
  const myHints = mergeHints(current.myHints, incoming.myHints)
  const aiHintReceived = me.aiHintUsed || myHints.some((hint) => hint.ai)
  return {
    ...incoming,
    status: laterStatus(current.status, incoming.status),
    startsAt: incoming.startsAt ?? current.startsAt,
    endsAt: incoming.endsAt ?? current.endsAt,
    // 어느 스냅숏이 더 늦게 만든 것인지 가리는 기준이라 뒤로 돌리지 않는다.
    serverNow: newer.serverNow,
    me,
    opponent: mergeOpponent(current.opponent, incoming.opponent),
    mySubmissions: mergeById(current.mySubmissions, incoming.mySubmissions, mergeMySubmission),
    opponentSubmissions: mergeById(current.opponentSubmissions, incoming.opponentSubmissions, mergeOpponentSubmission),
    myHints,
    // 앞으로만 가는 값이 아니라서 더 늦게 만든 스냅숏의 것을 쓴다(위의 설명).
    aiHintRequestedAt: aiHintReceived ? null : newer.aiHintRequestedAt,
    // 이벤트로 채운 결과는 끝난 시각이 어림값이다(applyEvent의 BATTLE_FINISHED). 서버가 준 값이 있으면 그것을 쓴다.
    result: incoming.result ?? current.result,
  }
}

/** 내가 연 힌트(POST 응답)를 뷰에 더한다. AI 힌트면 답을 받았으니 기다리는 중 표시도 지운다. */
export function addHint(view: BattleView, hint: BattleHint): BattleView {
  if (hint.ai) {
    return {
      ...view,
      me: withAiHint(view.me, view.rules),
      myHints: mergeHints(view.myHints, [hint]),
      aiHintRequestedAt: null,
    }
  }
  return {
    ...view,
    me: { ...view.me, hintsUsed: Math.max(view.me.hintsUsed, hint.level) },
    myHints: mergeHints(view.myHints, [hint]),
  }
}

/** userId인 참가자를 바꾼다. 모르는 사람이면 null을 돌려준다. */
function updateParticipant(
  view: BattleView,
  userId: number,
  update: (participant: BattleParticipant) => BattleParticipant,
): BattleView | null {
  if (view.me.userId === userId) {
    return { ...view, me: update(view.me) }
  }
  if (view.opponent?.userId === userId) {
    return { ...view, opponent: update(view.opponent) }
  }
  return null
}

/** applyEvent의 결과. refresh가 true면 이벤트만으로는 다 알 수 없으니 서버에서 뷰를 다시 받아야 한다. */
export interface EventResult {
  view: BattleView
  refresh: boolean
}

/**
 * WebSocket 소식 하나를 뷰에 반영한다. 같은 소식을 두 번 반영해도, 이미 그 소식을 담은 스냅숏에 반영해도 결과는 같다.
 *
 * 이벤트에는 서버가 계산한 점수가 없다. 그래서 채점이 끝났다는 소식(DONE)을 받으면 refresh로 뷰를 다시 받아 틀린 수,
 * 맞힘, 점수를 서버의 값으로 맞춘다. 모르는 참가자나 제출에 관한 소식(그 앞 소식을 놓쳤다)도 다시 받아 메운다.
 *
 * @param serverNowMs 지금 서버 시각의 어림값. BATTLE_FINISHED에 끝난 시각이 없어서 그 자리를 채우는 데만 쓴다.
 */
export function applyEvent(view: BattleView, event: BattleEvent, serverNowMs: number): EventResult {
  if (event.battleId !== view.id) {
    return { view, refresh: false }
  }
  switch (event.type) {
    case 'PLAYER_JOINED': {
      if (event.userId === view.me.userId || view.opponent?.userId === event.userId) {
        return { view, refresh: false }
      }
      if (view.opponent !== null) {
        // 방에는 두 명만 들어올 수 있다. 다른 사람이 상대로 들어왔다는 것은 뷰가 틀렸다는 뜻이다.
        return { view, refresh: true }
      }
      const opponent: BattleParticipant = {
        userId: event.userId,
        nickname: event.nickname,
        host: false,
        ready: false,
        wrongCount: 0,
        hintsUsed: 0,
        aiHintUsed: false,
        solved: false,
        solvedAt: null,
        scoreSeconds: null,
      }
      return { view: { ...view, opponent }, refresh: false }
    }

    case 'PLAYER_READY': {
      const next = updateParticipant(view, event.userId, (participant) => ({ ...participant, ready: true }))
      return next === null ? { view, refresh: true } : { view: next, refresh: false }
    }

    case 'BATTLE_STARTED':
      // 둘 다 준비해야 시작하므로 두 사람 모두 준비한 것으로 둔다.
      return {
        view: {
          ...view,
          status: laterStatus(view.status, 'IN_PROGRESS'),
          startsAt: view.startsAt ?? event.startsAt,
          endsAt: view.endsAt ?? event.endsAt,
          me: { ...view.me, ready: true },
          opponent: view.opponent === null ? null : { ...view.opponent, ready: true },
        },
        // 상대가 들어왔다는 소식을 놓쳤으면 상대가 없는 채로 시작하게 되므로 다시 받는다.
        refresh: view.opponent === null,
      }

    case 'OPPONENT_SUBMITTED': {
      const judged = event.status === 'DONE'
      // 토픽으로 오므로 내가 낸 제출의 소식도 온다. 그것은 내 제출 목록에 반영한다.
      if (event.userId === view.me.userId) {
        const submission: BattleSubmission = {
          id: event.submissionId,
          submittedAt: event.submittedAt,
          status: event.status,
          verdict: event.verdict,
          failedCase: null,
          timeMs: null,
        }
        const mySubmissions = mergeById(view.mySubmissions, [submission], mergeMySubmission)
        return { view: { ...view, mySubmissions }, refresh: judged }
      }
      if (view.opponent?.userId === event.userId) {
        const submission: OpponentSubmission = {
          id: event.submissionId,
          submittedAt: event.submittedAt,
          status: event.status,
          verdict: event.verdict,
        }
        const opponentSubmissions = mergeById(view.opponentSubmissions, [submission], mergeOpponentSubmission)
        return { view: { ...view, opponentSubmissions }, refresh: judged }
      }
      return { view, refresh: true }
    }

    case 'HINT_USED': {
      const ai = event.level === AI_HINT_LEVEL
      const next = updateParticipant(view, event.userId, (participant) =>
        ai
          ? withAiHint(participant, view.rules)
          : { ...participant, hintsUsed: Math.max(participant.hintsUsed, event.level) },
      )
      if (next === null) {
        return { view, refresh: true }
      }
      const mine = event.userId === view.me.userId
      // 내가 연 힌트의 글은 POST 응답으로 받는다. 다른 탭에서 같은 닉네임으로 열었거나, 새로고침하기 전에 보낸 AI 힌트
      // 요청의 답이 적혔으면 이 탭에는 글이 없으니 다시 받는다.
      const missingMyHint = mine && !view.myHints.some((hint) => hint.level === event.level)
      // 내 AI 힌트가 적혔으니 더는 답을 기다리는 중이 아니다.
      return { view: mine && ai ? { ...next, aiHintRequestedAt: null } : next, refresh: missingMyHint }
    }

    case 'SUBMISSION_RESULT': {
      const existing = view.mySubmissions.find((submission) => submission.id === event.submissionId)
      if (existing === undefined) {
        // 제출 시각을 몰라 목록에 넣을 수 없다. 다시 받은 뷰에 들어 있다.
        return { view, refresh: true }
      }
      const judged: BattleSubmission = {
        ...existing,
        status: 'DONE',
        verdict: event.verdict,
        failedCase: event.failedCase,
        timeMs: event.timeMs,
      }
      const mySubmissions = view.mySubmissions.map((submission) => (submission.id === judged.id ? judged : submission))
      return { view: { ...view, mySubmissions }, refresh: true }
    }

    case 'BATTLE_FINISHED': {
      const finalById = new Map(event.participants.map((participant) => [participant.userId, participant]))
      const finalMe = finalById.get(view.me.userId)
      const finalOpponent = view.opponent === null ? undefined : finalById.get(view.opponent.userId)
      return {
        view: {
          ...view,
          status: laterStatus(view.status, event.status),
          me: finalMe === undefined ? view.me : mergeParticipant(view.me, finalMe),
          opponent:
            view.opponent === null || finalOpponent === undefined
              ? view.opponent
              : mergeParticipant(view.opponent, finalOpponent),
          // 이 소식에는 끝난 시각이 없어서 서버 시각의 어림값을 넣어 둔다. 곧 다시 받는 뷰가 서버의 값으로 바꾼다.
          result: view.result ?? {
            winnerUserId: event.winnerUserId,
            finishReason: event.finishReason,
            finishedAt: new Date(serverNowMs).toISOString(),
          },
        },
        refresh: true,
      }
    }
  }
}

/**
 * 화면에 보여 줄 단계. IN_PROGRESS는 서버 시각으로 셋으로 나눈다. 시작 시각 전은 카운트다운, 끝나는 시각부터는 서버가
 * 상태를 바꾸기 전이라도(1초마다 확인한다) 시간이 끝난 것으로 보여 준다.
 */
export type BattlePhase = 'waiting' | 'countdown' | 'playing' | 'finishing' | 'finished' | 'cancelled'

export function phaseAt(view: BattleView, serverNowMs: number): BattlePhase {
  switch (view.status) {
    case 'WAITING':
      return 'waiting'
    case 'IN_PROGRESS':
      if (view.startsAt !== null && serverNowMs < Date.parse(view.startsAt)) {
        return 'countdown'
      }
      if (view.endsAt !== null && serverNowMs >= Date.parse(view.endsAt)) {
        return 'finishing'
      }
      return 'playing'
    case 'FINISHING':
      return 'finishing'
    case 'FINISHED':
      return 'finished'
    case 'CANCELLED':
      return 'cancelled'
  }
}

/** 단계가 바뀌는 다음 서버 시각(시작 시각이나 끝나는 시각). 시계로 바뀔 일이 더 없으면 null */
export function nextPhaseChangeAt(view: BattleView, serverNowMs: number): number | null {
  if (view.status !== 'IN_PROGRESS') {
    return null
  }
  const boundaries = [view.startsAt, view.endsAt]
    .filter((time) => time !== null)
    .map((time) => Date.parse(time))
    .filter((time) => time > serverNowMs)
  return boundaries.length === 0 ? null : Math.min(...boundaries)
}

/** 참가자가 연 글 힌트 수. hintsUsed는 AI 힌트까지 센 수라서 AI 힌트를 받았으면 하나 뺀다. */
export function writtenHintsUsed(participant: BattleParticipant): number {
  return Math.max(0, participant.hintsUsed - (participant.aiHintUsed ? 1 : 0))
}

/**
 * 참가자가 지금까지 연 힌트의 벌점 합(초). 글 힌트는 1단계부터 차례로 열고, AI 힌트는 글 힌트를 모두 연 뒤에 받는다.
 * 아직 못 맞힌 사람의 "지금 맞히면 받을 점수"에 쓴다. 맞힌 사람의 점수는 서버가 정한다(정답을 낸 뒤에 연 힌트는 빠진다).
 */
export function hintPenaltyTotal(rules: BattleRules, participant: BattleParticipant): number {
  const written = rules.hintPenaltySeconds
    .slice(0, writtenHintsUsed(participant))
    .reduce((sum, seconds) => sum + seconds, 0)
  return written + (participant.aiHintUsed ? rules.aiHintPenaltySeconds : 0)
}

/**
 * 아직 못 맞힌 참가자가 지금 맞히면 받을 점수(초). 서버의 점수 계산과 같다.
 * 시작한 뒤 지난 초(내림) + 틀린 수 × 틀린 벌점 + 지금까지 연 힌트(AI 힌트 포함)의 벌점.
 * 틀린 수는 채점이 끝난 앞쪽 제출까지만 센 값이라, 채점 중인 제출이 틀리면 늘어난다.
 */
export function scoreIfSolvedAt(view: BattleView, participant: BattleParticipant, serverNowMs: number): number {
  const startsAt = view.startsAt === null ? serverNowMs : Date.parse(view.startsAt)
  const elapsedSeconds = Math.max(0, Math.floor((serverNowMs - startsAt) / 1000))
  return (
    elapsedSeconds + participant.wrongCount * view.rules.wrongPenaltySeconds + hintPenaltyTotal(view.rules, participant)
  )
}

/**
 * 지금 penaltySeconds만큼의 벌점이 붙은 힌트를 열면 그 요청이 대결을 바로 끝내고 내가 지는지. 서버는 힌트를 적은 요청에서
 * 곧바로 조기 종료(OPPONENT_CANNOT_WIN)를 확인하므로, 그 조건을 새 힌트의 벌점까지 넣어 똑같이 따진다. 상대가 이미 맞혔고,
 * 나는 못 맞혔고, 내 제출 중 채점 중인 것이 없고(있으면 서버가 그 결과를 기다린다), 지금 맞혀도 받을 점수에 새 힌트의
 * 벌점을 더한 값이 상대 점수 이상이면 true다. 점수가 같으면 먼저 맞힌 상대가 이기므로 "이상"이다.
 *
 * 글 힌트는 다음 단계의 벌점을, AI 힌트는 AI 힌트의 벌점을 넣는다. 서버는 AI 힌트를 답이 온 때 적고 그때 확인한다. 그래서
 * AI 힌트는 물을 때 false여도 답을 기다리는 사이 시간이 흘러 true가 될 수 있다(묻는 말이 그렇게 알린다).
 *
 * @param serverNowMs 지금 서버 시각의 어림값(이 컴퓨터 시각 + 시계 차이)
 * @param penaltySeconds 열려는 힌트의 벌점(초)
 */
export function openingHintEndsBattle(view: BattleView, serverNowMs: number, penaltySeconds: number): boolean {
  const { me, opponent } = view
  if (opponent === null || !opponent.solved || opponent.scoreSeconds === null || me.solved) {
    return false
  }
  if (view.mySubmissions.some((submission) => submission.status !== 'DONE')) {
    return false
  }
  return scoreIfSolvedAt(view, me, serverNowMs) + penaltySeconds >= opponent.scoreSeconds
}

/** 시작 시각부터 time까지 지난 초(내림). 맞힌 시각, 제출 시각을 "12:34"처럼 보여 줄 때 쓴다. */
export function secondsSinceStart(view: BattleView, time: string): number | null {
  if (view.startsAt === null) {
    return null
  }
  return Math.max(0, Math.floor((Date.parse(time) - Date.parse(view.startsAt)) / 1000))
}

/** 채점이 끝나지 않은 제출이 하나라도 있으면 true. 시간이 끝났을 때 무엇을 기다리는지 알려 주는 데 쓴다. */
export function hasPendingSubmission(view: BattleView): boolean {
  return [...view.mySubmissions, ...view.opponentSubmissions].some((submission) => submission.status !== 'DONE')
}

// ---------- 벌점 내역(6단계) ----------

/** 벌점 내역의 틀린 제출 한 줄 */
export interface WrongPenaltyRow {
  submissionId: number
  /** 시작한 뒤 제출할 때까지 지난 초(내림). 시작 시각을 모르면 null */
  elapsedSeconds: number | null
  verdict: Verdict
  /** 처음 틀린 테스트의 이름(예: "02"). 없으면 null */
  failedCase: string | null
  penaltySeconds: number
}

/** 벌점 내역의 힌트 한 줄. 글 힌트는 단계 순서, AI 힌트는 맨 뒤다. */
export interface HintPenaltyRow {
  /** 1, 2는 글 힌트, AI_HINT_LEVEL(3)은 AI 힌트 */
  level: number
  ai: boolean
  /** 이 힌트의 벌점(초). 서버가 힌트와 함께 보낸 값이고, 글이 아직 없으면 규칙(rules)의 값이다. */
  penaltySeconds: number
  /** 점수에 들었는지. 맞힌 뒤(정답을 제출한 뒤)에 연 힌트만 false다. 아직 못 맞혔으면 모두 true다. */
  counted: boolean
}

/** penaltyBreakdown의 결과. 합계는 모두 초다. */
export interface PenaltyBreakdown {
  /** 점수에 드는 틀린 제출. 오래된 것부터 */
  wrong: WrongPenaltyRow[]
  /** 연 힌트. 글 힌트 단계 순서, AI 힌트 맨 뒤 */
  hints: HintPenaltyRow[]
  /** 틀린 제출의 벌점 합. 늘 틀린 수(wrongCount) × 틀린 벌점이다(wrong의 줄 수와 잠깐 다를 수 있다). */
  wrongTotal: number
  /** 점수에 든 글 힌트의 벌점 합 */
  writtenHintTotal: number
  /** 점수에 든 AI 힌트의 벌점 */
  aiTotal: number
  /** 점수에 든 벌점의 합계. 점수 = 시작한 뒤 지난 초 + total */
  total: number
  /** 맞혀서 서버가 점수를 정했으면 true. 그러면 total은 서버의 점수에서 구한 값이다. */
  final: boolean
  /** 내역 아래에 덧붙일 설명. 없으면 null */
  note: string | null
}

/** 맞힌 뒤에 연 힌트가 있어 힌트 줄의 합과 점수에 든 벌점이 다를 때 덧붙이는 설명 */
export const HINTS_AFTER_SOLVE_NOTE = '맞힌 뒤에 연 힌트는 벌점에 들지 않아요.'

/** 서버가 틀린 수에 넣는 판정(BattleScoring.evaluate). CE와 SYSTEM_ERROR는 벌점 없이 넘어간다. */
const WRONG_VERDICTS: ReadonlySet<Verdict> = new Set<Verdict>(['WA', 'TLE', 'MLE', 'RE'])

/**
 * 서버가 틀린 수를 세는 규칙(api의 BattleScoring.evaluate)을 그대로 따라 점수에 드는 틀린 제출을 고른다.
 * 제출 순서(제출 시각, 같으면 id)로 훑으며, 채점이 끝나지 않은 제출을 만나면 멈추고(그 제출이 정답일 수 있다), 맞은 제출(AC)을
 * 만나도 멈춘다(그 뒤는 세지 않는다). 틀렸습니다, 시간 초과, 메모리 초과, 런타임 에러를 세고 컴파일 에러와 채점 오류는 넘어간다.
 */
function wrongPenaltyRows(view: BattleView, submissions: readonly BattleSubmission[]): WrongPenaltyRow[] {
  const rows: WrongPenaltyRow[] = []
  for (const submission of [...submissions].sort(bySubmittedAt)) {
    const { verdict } = submission
    // 판정 없이 DONE인 제출은 서버에서는 오류다. 화면에서는 더 셀 수 없으니 채점 중인 제출처럼 멈춘다.
    if (submission.status !== 'DONE' || verdict === null || verdict === 'AC') {
      break
    }
    if (WRONG_VERDICTS.has(verdict)) {
      rows.push({
        submissionId: submission.id,
        elapsedSeconds: secondsSinceStart(view, submission.submittedAt),
        verdict,
        failedCase: submission.failedCase,
        penaltySeconds: view.rules.wrongPenaltySeconds,
      })
    }
  }
  return rows
}

/**
 * 참가자가 연 힌트를 벌점 줄로 만든다. 글 힌트는 단계 순서, AI 힌트는 맨 뒤다(힌트는 이 순서로만 열 수 있다).
 * 글이 아직 오지 않은 힌트(HINT_USED 소식이 다시 받는 뷰보다 먼저 왔다)도 연 수(hintsUsed, aiHintUsed)대로 넣고 벌점은 규칙에서
 * 가져온다. 그래야 줄의 합이 "지금 맞히면" 점수에 든 힌트 벌점과 같다.
 */
function openedHintRows(view: BattleView, participant: BattleParticipant, hints: readonly BattleHint[]) {
  const { rules } = view
  const written = new Map(hints.filter((hint) => !hint.ai).map((hint) => [hint.level, hint]))
  const writtenLevels = new Set([...written.keys()])
  for (let level = 1; level <= writtenHintsUsed(participant); level++) {
    writtenLevels.add(level)
  }
  const rows: Omit<HintPenaltyRow, 'counted'>[] = [...writtenLevels]
    .sort((a, b) => a - b)
    .map((level) => ({
      level,
      ai: false,
      penaltySeconds: written.get(level)?.penaltySeconds ?? rules.hintPenaltySeconds.at(level - 1) ?? 0,
    }))
  const aiHint = hints.find((hint) => hint.ai)
  if (aiHint !== undefined) {
    rows.push({ level: aiHint.level, ai: true, penaltySeconds: aiHint.penaltySeconds })
  } else if (participant.aiHintUsed) {
    rows.push({ level: AI_HINT_LEVEL, ai: true, penaltySeconds: rules.aiHintPenaltySeconds })
  }
  return rows
}

/**
 * 맞힌 사람의 점수에 든 힌트 벌점(serverHintSeconds)에 맞는, 앞에서부터 센 힌트 줄 수. 힌트는 1단계, 2단계, AI 순서로만
 * 열리고(AI 힌트의 시각은 답을 받아 적은 때라서 글 힌트보다 늦다) 서버는 정답 제출보다 먼저 연 것만 세므로, 점수에 든 힌트는
 * 늘 앞쪽 몇 줄이다. 서버의 대결 시각은 밀리초까지만 있어서(BattleClock) 화면이 계산한 맞힌 때의 초는 서버와 같다. 그래서
 * 합이 딱 맞는 줄 수만 받는다. 같은 합이면 긴 쪽(벌점 0초 줄을 넣은 쪽)을 고른다. 0초 줄은 합을 바꾸지 않으므로, 정말로 빠진
 * 줄 뒤에 있을 때만 빠진 줄이 된다(힌트는 차례로 열리고 AI 힌트의 벌점은 늘 0보다 크다).
 * 맞는 줄 수가 없으면(규칙이 바뀌는 등 예상 밖) null
 */
function countedHintPrefix(rows: readonly { penaltySeconds: number }[], serverHintSeconds: number): number | null {
  let best: number | null = null
  let bestGap = Number.POSITIVE_INFINITY
  let sum = 0
  for (let count = 0; count <= rows.length; count++) {
    if (count > 0) {
      sum += rows[count - 1].penaltySeconds
    }
    const gap = Math.abs(sum - serverHintSeconds)
    if (gap <= bestGap) {
      best = count
      bestGap = gap
    }
  }
  return bestGap === 0 ? best : null
}

/**
 * 내 벌점 내역(현황 띠의 벌점 칸, 오른쪽 패널의 "벌점 내역"). 합계는 점수 계산과 같은 값을 쓴다.
 *
 * - 아직 못 맞혔으면: 틀린 벌점 = 틀린 수(wrongCount) × 틀린 벌점, 힌트 벌점 = hintPenaltyTotal(글 힌트와 AI 힌트로 나눈다).
 *   total은 그 합이라 scoreIfSolvedAt(view, me, now) − 시작한 뒤 지난 초와 같다.
 * - 틀린 제출 줄(wrong)은 서버의 규칙(wrongPenaltyRows)으로 내 제출에서 고른다. 판정은 소식으로 먼저 오고 틀린 수는
 *   그 뒤 다시 받은 뷰에서 바뀌므로 줄 수가 잠깐 틀린 수와 다를 수 있다. 그때도 줄은 그대로 두고 합계는 틀린 수로 센다.
 * - 맞혔으면(final): total = 서버의 점수 − 맞힌 때까지 지난 초(내림). 맞힌 뒤(정답 제출 뒤)에 연 힌트는 서버가 세지 않으므로
 *   힌트 줄의 합과 다를 수 있다. 그때는 세지 않은 줄을 counted=false로 두고 note(HINTS_AFTER_SOLVE_NOTE)를 단다.
 * - 힌트를 연 시각은 뷰에 없다(서버가 보내지 않는다). 그래서 힌트 줄은 시각 없이 단계 순서로만 놓는다.
 *
 * @param who 누구의 내역인지. 상대는 제출의 실패한 테스트와 힌트 글이 뷰에 없어서 지금은 나('me')만 된다.
 */
export function penaltyBreakdown(view: BattleView, who: 'me'): PenaltyBreakdown {
  const participant = view[who]
  const { rules } = view
  const wrong = wrongPenaltyRows(view, view.mySubmissions)
  const rows = openedHintRows(view, participant, view.myHints)
  const wrongTotal = participant.wrongCount * rules.wrongPenaltySeconds

  const solvedAt = participant.solved ? participant.solvedAt : null
  const elapsedAtSolve = solvedAt === null ? null : secondsSinceStart(view, solvedAt)
  if (participant.scoreSeconds === null || elapsedAtSolve === null) {
    // 아직 못 맞혔다(또는 점수가 아직 오지 않았다). "지금 맞히면" 점수와 같은 규칙으로 센다.
    const aiTotal = participant.aiHintUsed ? rules.aiHintPenaltySeconds : 0
    const writtenHintTotal = hintPenaltyTotal(rules, participant) - aiTotal
    return {
      wrong,
      hints: rows.map((row) => ({ ...row, counted: true })),
      wrongTotal,
      writtenHintTotal,
      aiTotal,
      total: wrongTotal + writtenHintTotal + aiTotal,
      final: false,
      note: null,
    }
  }

  const serverTotal = participant.scoreSeconds - elapsedAtSolve
  const countedRows = countedHintPrefix(rows, serverTotal - wrongTotal)
  const hints = rows.map((row, index) => ({ ...row, counted: countedRows === null || index < countedRows }))
  const sumOf = (ai: boolean) =>
    hints.filter((row) => row.counted && row.ai === ai).reduce((sum, row) => sum + row.penaltySeconds, 0)
  const writtenHintTotal = sumOf(false)
  const aiTotal = sumOf(true)
  // 줄로 맞춰 본 값이 있으면 그것을 쓴다(딱 맞으므로 서버 점수에서 구한 값과 같다). 없으면 서버 점수에서 구한 값이다.
  const total = countedRows === null ? serverTotal : wrongTotal + writtenHintTotal + aiTotal
  const nominalTotal = wrongTotal + rows.reduce((sum, row) => sum + row.penaltySeconds, 0)
  return {
    wrong,
    hints,
    wrongTotal,
    writtenHintTotal,
    aiTotal,
    total,
    final: true,
    note: total === nominalTotal ? null : HINTS_AFTER_SOLVE_NOTE,
  }
}
