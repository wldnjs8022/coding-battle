import { useEffect, useState } from 'react'
import { apiFetch, toApiError, type ApiError } from './client.ts'

export type ApiState<T> =
  | { status: 'loading' }
  | { status: 'error'; error: ApiError }
  | { status: 'success'; data: T }

/**
 * path로 GET 요청을 보내고, 화면에 그리기 좋은 상태(loading / error / success)로 돌려준다.
 * path가 바뀌면 이전 요청을 취소하고 새로 보낸다.
 *
 * refreshKey를 바꾸면 path가 같아도 다시 요청한다. 이때는 새 응답이 올 때까지 이전 결과를 그대로 보여 준다.
 * (예: 채점이 끝날 때마다 1씩 늘어나는 수를 넘기면 그때마다 목록을 새로 받는다)
 *
 * 개발 모드에서는 React StrictMode가 effect를 두 번 실행하므로 첫 요청은 바로 취소된다.
 */
export function useApi<T>(path: string, refreshKey = 0): ApiState<T> {
  // 어느 path의 결과인지 함께 저장해 두어야, path가 바뀐 직후 이전 결과를 보여 주지 않는다.
  const [result, setResult] = useState<{ path: string; state: ApiState<T> } | null>(null)

  useEffect(() => {
    const controller = new AbortController()

    async function load() {
      let state: ApiState<T>
      try {
        const data = await apiFetch<T>(path, { signal: controller.signal })
        state = { status: 'success', data }
      } catch (error) {
        state = { status: 'error', error: toApiError(error) }
      }
      // 화면을 떠났거나 path가 바뀌어 취소한 요청이면 결과를 버린다.
      if (!controller.signal.aborted) {
        setResult({ path, state })
      }
    }

    load()
    return () => controller.abort()
  }, [path, refreshKey])

  if (result === null || result.path !== path) {
    return { status: 'loading' }
  }
  return result.state
}
