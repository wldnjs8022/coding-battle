import type { ApiError } from '../api/client.ts'
import type { BattleEvent, BattleHint, BattleView } from '../api/types.ts'
import type { ConnectionStatus } from './battleSocket.ts'
import { describeMyChanges, describeOpponentChanges, formatDuration, resultHeadline } from './battleText.ts'
import { addHint, applyEvent, type BattlePhase, mergeView, phaseAt } from './battleView.ts'

// 대결 방 화면의 상태와 그 상태를 바꾸는 reducer. 네트워크와 타이머는 useBattleRoom.ts가 맡고, 여기는 받은 것을
// 반영하기만 한다(순수 함수). 시각이 필요한 동작에는 부른 쪽이 잰 Date.now()를 now로 담아 보낸다.

/** 화면 읽기 프로그램에 알려 줄 문장 하나 */
export interface Announcement {
  id: number
  text: string
}

/** 알림은 최근 것 몇 개만 둔다. 화면 읽기 프로그램은 새로 붙은 것만 읽으므로 옛것을 지워도 된다. */
const MAX_ANNOUNCEMENTS = 5

export type RoomLoad =
  | { status: 'loading' }
  | { status: 'loaded' }
  // 없는 대결이거나 참가자가 아니다(404).
  | { status: 'notFound' }
  // 처음 불러오기에 실패했다. 이미 뷰가 있을 때의 실패(다시 받기)는 여기에 오지 않고 지금 뷰를 그대로 보여 준다.
  | { status: 'failed'; error: ApiError }

export interface RoomState {
  load: RoomLoad
  view: BattleView | null
  /**
   * 서버 시계와 이 컴퓨터 시계의 차이(ms). 서버 시각 ≈ Date.now() + offsetMs.
   * 뷰를 받을 때마다(그리고 BATTLE_STARTED 소식을 받을 때) serverNow에서 받은 때의 Date.now()를 빼서 다시 재고,
   * 잰 값을 그대로 쓰지 않고 nextOffset으로 고른다(늦게 온 응답 때문에 뒤로 가지 않게 한다).
   * 남은 시간과 카운트다운은 모두 이 값으로 계산한다. 브라우저 시계만 쓰면 두 컴퓨터의 시계가 어긋난 만큼 틀린다.
   */
  offsetMs: number
  /**
   * 마지막으로 상태를 바꾼 때의 Date.now(). 화면의 단계(카운트다운, 대결 중 등)는 이 시각으로 정한다. 렌더링 중에
   * Date.now()를 부르지 않으려는 것이다. 단계가 시계 때문에 바뀌는 때(시작 시각, 끝나는 시각)에는 tick이 이 값을 새로 잰다.
   */
  clockMs: number
  connection: ConnectionStatus
  /** 내 제출의 채점 설명(컴파일 에러 내용 등). 제출 id → message. BattleView에는 없어서 따로 모은다. */
  messages: Readonly<Record<number, string | null>>
  announcements: readonly Announcement[]
  nextAnnouncementId: number
  /** 뷰를 서버에서 다시 받아야 할 때마다 1씩 는다. useBattleRoom의 effect가 이 값이 바뀌면 GET을 보낸다. */
  refreshRequests: number
  /**
   * 대결 화면의 채점 결과 상자(BattleResultBox)가 지금 보여 주는 내 제출. 상자와 같은 규칙으로 따라간다. 아직 이 탭에서
   * 내지 않았으면 가장 최근 제출(latest), 내는 중이거나 내기에 실패했으면 아무것도(none), 냈으면 그 제출이다.
   * 상자가 읽는 판정을 알림 영역이 또 읽지 않으려는 것이다(withAnnouncements).
   */
  resultBox: ResultBoxTarget
}

/** 채점 결과 상자가 보여 주는 제출(RoomState.resultBox) */
export type ResultBoxTarget = { kind: 'latest' } | { kind: 'none' } | { kind: 'submission'; id: number }

export type RoomAction =
  | { type: 'retry' }
  /** requestedAt은 그 뷰를 받으려고 요청을 보낸 때의 Date.now()다. 모르면(소식 등) 비워 둔다(nextOffset). */
  | { type: 'snapshot'; view: BattleView; now: number; requestedAt?: number }
  /** 제출 요청을 보내기 시작했다. 결과 상자는 "제출하는 중…"을 보여 준다. */
  | { type: 'submitting' }
  /** 서버가 제출을 받았다. 결과 상자는 이 제출을 따라간다. */
  | { type: 'submitted'; id: number }
  /** 제출 요청이 실패했다. 결과 상자는 에러를 보여 준다. */
  | { type: 'submitFailed' }
  | { type: 'event'; event: BattleEvent; now: number }
  | { type: 'hintOpened'; hint: BattleHint; now: number }
  | { type: 'notFound' }
  | { type: 'loadFailed'; error: ApiError }
  | { type: 'connection'; status: ConnectionStatus }
  | { type: 'message'; submissionId: number; message: string | null }
  | { type: 'tick'; now: number }
  | { type: 'refresh' }

export function initialRoomState(now: number): RoomState {
  return {
    load: { status: 'loading' },
    view: null,
    offsetMs: 0,
    clockMs: now,
    connection: 'connecting',
    messages: {},
    announcements: [],
    nextAnnouncementId: 1,
    refreshRequests: 0,
    resultBox: { kind: 'latest' },
  }
}

/** 새로 잰 시계 차이가 지금 값과 이보다 크게 다르면 시계가 바뀐 것으로 본다(nextOffset). */
const CLOCK_CHANGE_MS = 1000

/**
 * 받은 serverNow와 받은 때의 이 컴퓨터 시각으로 두 시계의 차이를 다시 재서, 앞으로 쓸 값을 고른다.
 *
 * 잰 값은 serverNow를 찍은 뒤 응답을 처리하기까지 걸린 시간만큼 실제 차이보다 작다. 그래서 둘 중 큰 값이 실제에 더
 * 가깝다. 늦게 처리한 응답의 작은 값으로 바꾸면 서버 시각의 어림값이 뒤로 가서, 끝나는 시각을 지나 "시간이 끝났어요"로
 * 바뀐 화면이 대결 화면으로 돌아갈 수 있다. 그래서 큰 값을 남긴다.
 *
 * 다만 이 컴퓨터나 서버의 시계가 바뀌었으면 작은 값으로도 맞춰야 한다. 그래서 요청을 보내고 1초 안에 받은 응답(시간을
 * 믿을 수 있는 표본)이 1초보다 크게 다를 때만 새 값을 쓴다. 요청을 보낸 때를 모르는 표본(BATTLE_STARTED 소식 등)이나
 * 오래 걸린 응답은 큰 값 쪽으로만 쓴다. 확인 창(confirm)이 떠 있는 동안에는 받은 응답과 소식이 창이 닫힐 때까지 처리되지
 * 않아서, 그런 표본은 몇 초씩 늦을 수 있다. 처음 잰 값(아직 뷰가 없다)은 그대로 쓰고, serverNow를 읽지 못하면 지금 값을 둔다.
 *
 * @param requestedAt 이 응답을 받으려고 요청을 보낸 때의 Date.now(). 모르면 undefined
 */
function nextOffset(state: RoomState, serverNow: string, receivedAt: number, requestedAt?: number): number {
  const serverMs = Date.parse(serverNow)
  if (Number.isNaN(serverMs)) {
    return state.offsetMs
  }
  const measured = serverMs - receivedAt
  if (state.view === null) {
    return measured
  }
  const trustworthy = requestedAt !== undefined && receivedAt - requestedAt <= CLOCK_CHANGE_MS
  if (trustworthy && Math.abs(measured - state.offsetMs) > CLOCK_CHANGE_MS) {
    return measured
  }
  return Math.max(measured, state.offsetMs)
}

/** 대결 화면이 떠 있을 때 결과 상자가 보여 주는 내 제출의 id. 없으면 undefined */
function resultBoxSubmissionId(state: RoomState, view: BattleView): number | undefined {
  switch (state.resultBox.kind) {
    case 'latest':
      return view.mySubmissions.at(-1)?.id
    case 'none':
      return undefined
    case 'submission':
      return state.resultBox.id
  }
}

/** 지금 상태의 화면 단계. 뷰가 없으면 null */
export function roomPhase(state: RoomState): BattlePhase | null {
  return state.view === null ? null : phaseAt(state.view, state.clockMs + state.offsetMs)
}

/** 단계가 바뀔 때 알릴 문장. 처음 불러왔을 때(이전 단계가 없다)는 알리지 않는다. */
function phaseChangeText(before: BattlePhase | null, after: BattlePhase | null, view: BattleView): string | null {
  if (before === null || after === null || before === after) {
    return null
  }
  switch (after) {
    case 'waiting':
      return null
    case 'countdown':
      return '둘 다 준비했어요. 곧 대결이 시작돼요.'
    case 'playing':
      return `대결이 시작됐어요. ${formatDuration(view.rules.durationSeconds)} 안에 풀어 주세요.`
    case 'finishing':
      return '시간이 끝났어요.'
    case 'finished':
      return `대결이 끝났어요. ${resultHeadline(view)}`
    case 'cancelled':
      return '방이 닫혔어요.'
  }
}

/** 뷰나 시각이 바뀐 뒤의 상태에, 그 사이 달라진 것을 알리는 문장을 붙인다. */
function withAnnouncements(before: RoomState, after: RoomState): RoomState {
  if (before.view === null || after.view === null) {
    return after
  }
  const afterPhase = roomPhase(after)
  // 채점 결과 상자는 대결 화면(playing)에만 있다. 상자가 보여 주는 제출의 판정은 상자가 읽으므로 빼고 알린다.
  const boxShowsId = afterPhase === 'playing' ? resultBoxSubmissionId(after, after.view) : undefined
  const texts = [
    ...describeMyChanges(before.view, after.view, boxShowsId),
    ...describeOpponentChanges(before.view, after.view),
  ]
  const phaseText = phaseChangeText(roomPhase(before), afterPhase, after.view)
  if (phaseText !== null) {
    texts.push(phaseText)
  }
  if (texts.length === 0) {
    return after
  }
  const added = texts.map((text, index) => ({ id: after.nextAnnouncementId + index, text }))
  return {
    ...after,
    announcements: [...after.announcements, ...added].slice(-MAX_ANNOUNCEMENTS),
    nextAnnouncementId: after.nextAnnouncementId + added.length,
  }
}

export function roomReducer(state: RoomState, action: RoomAction): RoomState {
  switch (action.type) {
    case 'retry':
      return { ...state, load: { status: 'loading' } }

    case 'snapshot':
      return withAnnouncements(state, {
        ...state,
        load: { status: 'loaded' },
        view: mergeView(state.view, action.view),
        offsetMs: nextOffset(state, action.view.serverNow, action.now, action.requestedAt),
        clockMs: action.now,
      })

    case 'submitting':
      return { ...state, resultBox: { kind: 'none' } }

    case 'submitted':
      return { ...state, resultBox: { kind: 'submission', id: action.id } }

    case 'submitFailed':
      return { ...state, resultBox: { kind: 'none' } }

    case 'event': {
      // 구독은 첫 뷰를 받은 뒤에 하므로 뷰 없이 소식이 오지는 않는다.
      if (state.view === null) {
        return state
      }
      const { event } = action
      // 소식은 요청에 대한 응답이 아니라서 언제 보냈는지 모른다. 그래서 시계 차이를 큰 값 쪽으로만 고친다(nextOffset).
      const offsetMs =
        event.type === 'BATTLE_STARTED' ? nextOffset(state, event.serverNow, action.now) : state.offsetMs
      const applied = applyEvent(state.view, event, action.now + offsetMs)
      const messages =
        event.type === 'SUBMISSION_RESULT' ? { ...state.messages, [event.submissionId]: event.message } : state.messages
      return withAnnouncements(state, {
        ...state,
        view: applied.view,
        offsetMs,
        clockMs: action.now,
        messages,
        refreshRequests: state.refreshRequests + (applied.refresh ? 1 : 0),
      })
    }

    case 'hintOpened':
      if (state.view === null) {
        return state
      }
      return { ...state, view: addHint(state.view, action.hint), clockMs: action.now }

    case 'notFound':
      return { ...state, load: { status: 'notFound' } }

    case 'loadFailed':
      // 이미 보여 주고 있는 뷰가 있으면 다시 받기에 실패한 것이다. 화면은 그대로 두고 다음 소식이나 재연결을 기다린다.
      return state.view === null ? { ...state, load: { status: 'failed', error: action.error } } : state

    case 'connection':
      return state.connection === action.status ? state : { ...state, connection: action.status }

    case 'message':
      return { ...state, messages: { ...state.messages, [action.submissionId]: action.message } }

    case 'tick':
      return withAnnouncements(state, { ...state, clockMs: action.now })

    case 'refresh':
      return { ...state, refreshRequests: state.refreshRequests + 1 }
  }
}
