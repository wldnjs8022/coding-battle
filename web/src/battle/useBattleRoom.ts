import { useCallback, useEffect, useReducer, useRef } from 'react'
import {
  forfeitBattle,
  getBattle,
  leaveBattle,
  openBattleHint,
  readyBattle,
  requestBattleAiHint,
  submitBattleCode,
} from '../api/battles.ts'
import { getSubmission, toApiError } from '../api/client.ts'
import type { CreateSubmissionResponse } from '../api/types.ts'
import { initialRoomState, roomPhase, roomReducer } from './battleRoomState.ts'
import { openBattleSocket, type SubscribeDecision } from './battleSocket.ts'
import { nextPhaseChangeAt } from './battleView.ts'

/** 시작·끝나는 시각에 맞춘 타이머를 이만큼 늦게 깨운다. 경계 바로 앞에서 깨어 단계를 잘못 고르지 않게 한다. */
const TIMER_SLACK_MS = 20

/**
 * 대결 방 하나의 상태를 들고, 서버와 맞춘다.
 *
 * 1. 처음에 GET /api/battles/{id}로 뷰를 받는다.
 * 2. 받으면 WebSocket(STOMP)을 연결한다. (다시) 연결될 때마다 뷰를 먼저 받고 구독한다(계약). 첫 연결은 1에서 막
 *    받았으므로 바로 구독한다. 구독한 뒤에 한 번 더 받는다. 뷰를 받은 때와 구독이 서버에 등록된 때 사이에 난 소식은
 *    어디로도 오지 않기 때문이다. 서버가 그 GET과 구독을 처리하는 순서까지는 정할 수 없어서 틈이 아주 좁아질 뿐이고,
 *    그 틈에 빠진 소식은 대개 다음 소식이 메운다(3). 뷰는 앞으로만 가게 합치므로(battleView.ts) 몇 번을 받아도 안전하다.
 * 3. 소식이 오면 뷰에 반영한다. 소식만으로 다 알 수 없을 때(채점이 끝나 점수가 바뀌었다 등)는 뷰를 다시 받는다.
 * 4. 준비, 나가기, 제출, 힌트, AI 힌트, 기권은 REST로 보낸다. 에러는 부른 쪽에서 보여 준다.
 *
 * 방마다 새로 마운트해서 써야 한다(key={battleId}).
 */
export function useBattleRoom(battleId: number) {
  const [state, dispatch] = useReducer(roomReducer, undefined, () => initialRoomState(Date.now()))
  // 지금 연결의 "뷰 다시 받기". 연결(아래 effect)이 만들고, 다른 effect와 동작 함수가 빌려 쓴다.
  const loadViewRef = useRef<(() => Promise<SubscribeDecision>) | null>(null)
  // 첫 불러오기를 다시 시도할 때마다 1씩 늘려 아래 effect를 처음부터 다시 돌린다.
  const [attempt, retryLoad] = useReducer((count: number) => count + 1, 0)

  useEffect(() => {
    const controller = new AbortController()
    let closeSocket: (() => void) | null = null

    /** 뷰를 받아 반영한다. 돌려주는 값은 이어서 소식을 구독할지다(battleSocket.ts의 SubscribeDecision). */
    async function loadView(): Promise<SubscribeDecision> {
      try {
        const requestedAt = Date.now()
        const view = await getBattle(battleId, controller.signal)
        dispatch({ type: 'snapshot', view, now: Date.now(), requestedAt })
        return 'subscribe'
      } catch (error) {
        if (controller.signal.aborted) {
          return 'stop'
        }
        const apiError = toApiError(error)
        if (apiError.status === 404) {
          // 없는 대결이거나 내가 참가자가 아니다(대결 중에 DB를 지웠을 때도). 구독해도 서버가 거절하므로 연결도 닫는다.
          dispatch({ type: 'notFound' })
          closeSocket?.()
          return 'stop'
        }
        // 401이면 apiFetch가 이미 로그인 화면으로 보냈다. 그 밖의 실패(api가 꺼졌다 등)가 구독하기 전에 받던 것이면,
        // 그 연결을 끊고 잠시 뒤 다시 연결하면서 다시 받는다(retry). 다른 때의 다시 받기는 실패해도 그대로 두고 다음
        // 소식이나 다시 연결을 기다린다. 이미 보여 주는 뷰가 있으면 reducer가 이 실패를 화면에 띄우지 않는다.
        dispatch({ type: 'loadFailed', error: apiError })
        return 'retry'
      }
    }

    async function start() {
      const decision = await loadView()
      if (decision !== 'subscribe' || controller.signal.aborted) {
        return
      }
      loadViewRef.current = loadView
      // 첫 연결은 바로 위에서 받은 뷰가 있으니 다시 받지 않고 구독한다.
      let justLoaded = true
      closeSocket = openBattleSocket(battleId, {
        beforeSubscribe: () => {
          if (justLoaded) {
            justLoaded = false
            return Promise.resolve('subscribe')
          }
          return loadView()
        },
        afterSubscribe: () => void loadView(),
        onEvent: (event) => dispatch({ type: 'event', event, now: Date.now() }),
        onStatusChange: (status) => dispatch({ type: 'connection', status }),
        // 토큰이 서버에서 거절됐는지 REST로 확인한다. 401이면 apiFetch가 로그인 화면으로 보낸다.
        onRejected: () => void loadView(),
      })
    }

    void start()
    return () => {
      controller.abort()
      closeSocket?.()
      loadViewRef.current = null
    }
  }, [battleId, attempt])

  // reducer가 뷰를 다시 받자고 하면(refreshRequests가 늘면) 받는다. 한 번에 여러 번 늘어도 한 번만 받는다.
  const { refreshRequests } = state
  useEffect(() => {
    if (refreshRequests > 0) {
      void loadViewRef.current?.()
    }
  }, [refreshRequests])

  // 시작 시각과 끝나는 시각에는 아무 소식이 없어도 화면의 단계가 바뀐다. 그때 맞춰 시계를 다시 잰다.
  const { view, offsetMs, clockMs } = state
  const nextChangeAt = view === null ? null : nextPhaseChangeAt(view, clockMs + offsetMs)
  useEffect(() => {
    if (nextChangeAt === null) {
      return
    }
    const delay = Math.max(0, nextChangeAt - (Date.now() + offsetMs)) + TIMER_SLACK_MS
    const timer = window.setTimeout(() => dispatch({ type: 'tick', now: Date.now() }), delay)
    return () => window.clearTimeout(timer)
  }, [nextChangeAt, offsetMs])

  /**
   * 상태를 바꾸는 요청을 보낸다. 409(이미 시작했다, 끝났다 등)는 화면의 뷰가 서버보다 늦었다는 뜻이므로 뷰를 다시 받는다.
   * 에러는 ApiError로 바꿔 다시 던진다.
   */
  const send = useCallback(async <T>(request: () => Promise<T>): Promise<T> => {
    try {
      return await request()
    } catch (error) {
      const apiError = toApiError(error)
      if (apiError.status === 409) {
        dispatch({ type: 'refresh' })
      }
      throw apiError
    }
  }, [])

  const ready = useCallback(async () => {
    const requestedAt = Date.now()
    const next = await send(() => readyBattle(battleId))
    dispatch({ type: 'snapshot', view: next, now: Date.now(), requestedAt })
  }, [battleId, send])

  /**
   * 시작 전의 방에서 나간다(방이 닫힌다). 그사이 대결이 시작됐으면 서버가 409로 거절하고, send가 뷰를 다시 받아
   * 화면이 카운트다운(이미 시작 시각이 지났으면 대결 화면)으로 바뀐다.
   */
  const leave = useCallback(async () => {
    const requestedAt = Date.now()
    const next = await send(() => leaveBattle(battleId))
    dispatch({ type: 'snapshot', view: next, now: Date.now(), requestedAt })
  }, [battleId, send])

  /** 대결 중에 기권한다(상대가 이긴다). */
  const forfeit = useCallback(async () => {
    const requestedAt = Date.now()
    const next = await send(() => forfeitBattle(battleId))
    dispatch({ type: 'snapshot', view: next, now: Date.now(), requestedAt })
  }, [battleId, send])

  const openHint = useCallback(async () => {
    const hint = await send(() => openBattleHint(battleId))
    dispatch({ type: 'hintOpened', hint, now: Date.now() })
  }, [battleId, send])

  /**
   * AI 힌트를 요청한다(5단계). code는 편집기의 지금 코드다. AI가 답할 때까지 끝나지 않는다. 그동안 들어온 소식과 다시 받은
   * 뷰는 그대로 반영된다. 받은 힌트는 글 힌트처럼 뷰에 더한다(addHint가 받는 중 표시도 지운다).
   * 실패하면 뷰를 다시 받는다. 기다리는 사이 받은 뷰는 아직 받는 중이라고 하고 있을 수 있고, 서버에 닿지 못한 실패라면
   * 서버가 힌트를 적었는지도 다시 받아야 안다. 409는 send가 이미 다시 받게 했다.
   */
  const requestAiHint = useCallback(
    async (code: string) => {
      try {
        const hint = await send(() => requestBattleAiHint(battleId, code))
        dispatch({ type: 'hintOpened', hint, now: Date.now() })
      } catch (error) {
        if (toApiError(error).status !== 409) {
          dispatch({ type: 'refresh' })
        }
        throw error
      }
    },
    [battleId, send],
  )

  /**
   * 코드를 낸다. 목록과 결과는 WebSocket 소식으로 채워진다. 결과 상자가 어느 제출을 보여 주는지를 방 상태에도 알려,
   * 상자가 읽지 않는 판정을 알림 영역이 읽게 한다(battleRoomState.ts의 resultBox). 대결 화면(BattleArena)이 이 함수를
   * 부르는 앞뒤에서 상자의 상태를 같은 순서로 바꾼다.
   */
  const submit = useCallback(
    async (code: string): Promise<CreateSubmissionResponse> => {
      dispatch({ type: 'submitting' })
      try {
        const created = await send(() => submitBattleCode(battleId, code))
        dispatch({ type: 'submitted', id: created.id })
        return created
      } catch (error) {
        dispatch({ type: 'submitFailed' })
        throw error
      }
    },
    [battleId, send],
  )

  /**
   * 내 제출의 채점 설명(컴파일 에러 내용 등)을 가져온다. 설명은 SUBMISSION_RESULT 소식에만 실려 오고 BattleView에는 없어서,
   * 새로고침한 뒤에는 이렇게 받아 와야 다시 보인다.
   */
  const loadMessage = useCallback(async (submissionId: number, signal: AbortSignal) => {
    try {
      const submission = await getSubmission(submissionId, signal)
      dispatch({ type: 'message', submissionId, message: submission.message })
    } catch (error) {
      if (!signal.aborted) {
        console.warn(`제출 ${submissionId}의 채점 설명을 가져오지 못했다.`, error)
      }
    }
  }, [])

  /** 뷰를 다시 받는다. (시간이 끝난 뒤 결과를 확인할 때 등) */
  const refresh = useCallback(() => dispatch({ type: 'refresh' }), [])

  /** 처음 불러오기에 실패했을 때 다시 시도한다. */
  const retry = useCallback(() => {
    dispatch({ type: 'retry' })
    retryLoad()
  }, [])

  return {
    state,
    phase: roomPhase(state),
    ready,
    leave,
    forfeit,
    openHint,
    requestAiHint,
    submit,
    loadMessage,
    refresh,
    retry,
  }
}
