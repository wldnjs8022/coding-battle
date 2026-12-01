import { useCallback, useEffect, useState } from 'react'
import { createSubmission, getSubmission, toApiError, type ApiError } from '../api/client.ts'
import type { Submission } from '../api/types.ts'

/** 채점 결과를 다시 물어보는 간격. 채점은 보통 1~10초 걸린다. */
const POLL_INTERVAL_MS = 1000

/** 제출 하나의 채점을 따라가는 상태 */
export type JudgeState =
  // 이 화면에서 아직 아무것도 제출하지 않았다.
  | { phase: 'idle' }
  // 제출 요청(POST)을 보내는 중
  | { phase: 'submitting' }
  // 채점이 끝나기를 기다리는 중. 1초마다 결과를 물어본다.
  | { phase: 'waiting'; id: number; status: 'PENDING' | 'JUDGING' }
  // 채점이 끝났다. (방금 낸 제출이거나, 내 제출 목록에서 불러온 지난 제출)
  | { phase: 'done'; submission: Submission }
  // 제출하거나 결과를 물어보다 실패했다. id가 있으면 그 제출의 결과를 다시 물어볼 수 있다.
  | { phase: 'failed'; error: ApiError; id: number | null }

/**
 * slug 문제에 코드를 제출하고, 채점이 끝날 때까지 결과를 물어본다(폴링).
 *
 * - 응답을 받고 1초 뒤에 다음 요청을 보낸다. setInterval과 달리 앞 요청이 늦어져도 요청이 겹치지 않는다.
 * - 화면을 떠나면(언마운트) effect 정리 함수가 진행 중인 요청과 타이머를 멈춘다.
 *   개발 모드의 StrictMode가 effect를 두 번 실행해도 첫 번째 것은 이렇게 바로 정리된다.
 * - 401이면 apiFetch가 로그인 상태를 지워 로그인 화면으로 보낸다. 그 밖의 에러는 failed 상태로 보여 준다.
 */
export function useJudge(slug: string) {
  const [state, setState] = useState<JudgeState>({ phase: 'idle' })
  // 채점이 끝날 때마다 1씩 늘어난다. 내 제출 목록을 다시 불러오는 신호로 쓴다.
  const [finishedCount, setFinishedCount] = useState(0)

  // 상태가 PENDING에서 JUDGING으로 바뀌어도 id가 같으면 effect를 다시 시작하지 않도록 id만 꺼내 둔다.
  const waitingId = state.phase === 'waiting' ? state.id : null

  useEffect(() => {
    if (waitingId === null) {
      return
    }
    const controller = new AbortController()
    let timer: number | undefined

    async function poll(id: number) {
      try {
        const submission = await getSubmission(id, controller.signal)
        if (controller.signal.aborted) {
          return
        }
        if (submission.status === 'DONE') {
          setState({ phase: 'done', submission })
          setFinishedCount((count) => count + 1)
        } else {
          setState({ phase: 'waiting', id, status: submission.status })
          timer = window.setTimeout(() => poll(id), POLL_INTERVAL_MS)
        }
      } catch (error) {
        // 정리 함수가 취소한 요청의 에러는 무시한다.
        if (!controller.signal.aborted) {
          setState({ phase: 'failed', error: toApiError(error), id })
        }
      }
    }

    poll(waitingId)
    return () => {
      controller.abort()
      window.clearTimeout(timer)
    }
  }, [waitingId])

  /** 코드를 제출하고 채점을 기다리기 시작한다. 제출에 성공하면 true를 돌려준다. */
  async function submit(code: string): Promise<boolean> {
    setState({ phase: 'submitting' })
    try {
      const created = await createSubmission({ problemSlug: slug, code })
      setState({ phase: 'waiting', id: created.id, status: created.status })
      return true
    } catch (error) {
      setState({ phase: 'failed', error: toApiError(error), id: null })
      return false
    }
  }

  /** 이미 낸 제출의 채점을 기다린다. (새로고침 전에 낸 제출, 결과를 물어보다 실패한 제출) */
  const waitFor = useCallback((id: number) => {
    setState({ phase: 'waiting', id, status: 'PENDING' })
  }, [])

  /**
   * 채점이 끝난 지난 제출의 결과를 보여 준다. (내 제출 목록에서 코드를 불러왔을 때)
   * 지금 낸 제출의 결과를 아직 보여 주지 못했으면 그쪽이 더 중요하므로 그대로 둔다(resultStillOwed).
   */
  function show(submission: Submission) {
    setState((current) => (resultStillOwed(current) ? current : { phase: 'done', submission }))
  }

  return { state, finishedCount, submit, waitFor, show }
}

/**
 * 지금 낸 제출의 결과를 아직 보여 주지 못했으면 true. 제출하는 중, 채점을 기다리는 중, 그리고 결과를 물어보다 실패해
 * "결과 다시 확인" 버튼을 보여 주는 중(id가 있는 failed)이다. 마지막 것을 지난 제출로 덮어쓰면 다시 물어볼 버튼이
 * 사라지고, 그 제출은 아직 내 제출 목록에도 없어서(목록은 채점이 끝날 때 다시 불러온다) 결과를 볼 길이 없어진다.
 */
function resultStillOwed(state: JudgeState): boolean {
  return state.phase === 'submitting' || state.phase === 'waiting' || (state.phase === 'failed' && state.id !== null)
}
