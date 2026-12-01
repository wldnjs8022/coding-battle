import { lazy, Suspense, useEffect, useRef, useState } from 'react'
import { getSubmission, toApiError } from '../api/client.ts'
import type { SubmissionSummary } from '../api/types.ts'
import { useApi } from '../api/useApi.ts'
import { useAuthState } from '../auth/authStore.ts'
import { readSavedCode, STARTER_CODE, useDraft, writeSavedCode } from '../editor/useDraft.ts'
import { formatDateTime } from './labels.ts'
import { ResultPanel } from './ResultPanel.tsx'
import { SubmissionHistory } from './SubmissionHistory.tsx'
import { useJudge } from './useJudge.ts'

// Monaco는 몇 MB나 돼서 이 화면에 처음 들어올 때 따로 받는다. 받는 동안에는 Suspense의 fallback을 보여 준다.
// 받지 못하면(예: 화면을 열어 둔 채 다시 빌드해서 파일 이름이 바뀌었다) lazy가 던지는 에러가 앱 전체를 지워 빈 화면이
// 된다. 그래서 편집기 자리에만 안내 문구를 보여 준다. 머리글과 문제 본문은 그대로 남는다.
const CodeEditor = lazy(() =>
  import('../editor/CodeEditor.tsx').catch((error: unknown) => {
    console.error(error)
    return { default: EditorLoadFailed }
  }),
)

function EditorLoadFailed() {
  return (
    <p className="editor-loading" role="alert">
      편집기를 불러오지 못했어요. 새로고침해 주세요.
    </p>
  )
}

const REPLACE_CONFIRM_MESSAGE = '편집기에 제출하지 않은 코드가 있어요. 이 제출의 코드로 바꿀까요?'

/**
 * 문제 화면의 편집기 쪽: 코드 편집기, 제출 버튼, 채점 결과, 내 제출 목록.
 * 문제마다 새로 마운트해서 써야 한다(key={slug}).
 */
export function ProblemWorkspace({ slug }: { slug: string }) {
  // 초안은 닉네임별로 저장한다(useDraft.ts). 이 화면은 RequireAuth 안에서만 그려지므로 실제로는 늘 loggedIn이다.
  const authState = useAuthState()
  const nickname = authState.status === 'loggedIn' ? authState.auth.user.nickname : ''
  const [code, saveDraft] = useDraft(nickname, slug)
  const judge = useJudge(slug)
  // 채점이 끝날 때마다 finishedCount가 늘어나서 목록을 다시 불러온다.
  const history = useApi<SubmissionSummary[]>(
    `/api/submissions?problemSlug=${encodeURIComponent(slug)}`,
    judge.finishedCount,
  )

  // await 뒤에서 code 변수를 읽으면 클릭했을 때의 값이다(그사이 더 입력했을 수 있다). 그래서 최신 코드를 ref에도 둔다.
  const latestCode = useRef(code)
  // 마지막으로 제출했거나 불러온 코드. 편집기 코드가 이것과 다르면 아직 어디에도 남지 않은 수정이 있는 것이다.
  // 초안처럼 localStorage에도 적어 둬서(useDraft.ts) 새로고침하거나 다른 화면에 다녀와도 기억한다.
  const [initialSavedCode] = useState(() => readSavedCode(nickname, slug))
  const savedCode = useRef(initialSavedCode)
  // 코드 불러오기 요청. 다른 항목을 또 누르면 앞의 요청을 취소한다.
  const loadRequest = useRef<AbortController | null>(null)
  const [loadNotice, setLoadNotice] = useState<string | null>(null)
  const [loadError, setLoadError] = useState<string | null>(null)

  const { phase } = judge.state
  const judging = phase === 'submitting' || phase === 'waiting'

  // 새로고침하거나 다른 화면에 다녀와서 다시 열었을 때 맨 위 제출이 아직 채점 중이면, 그 결과를 이어서 기다린다.
  const latest = history.status === 'success' ? history.data.at(0) : undefined
  const unfinishedId = latest !== undefined && latest.status !== 'DONE' ? latest.id : null
  const { waitFor } = judge
  useEffect(() => {
    if (phase === 'idle' && unfinishedId !== null) {
      waitFor(unfinishedId)
    }
  }, [phase, unfinishedId, waitFor])

  // 화면을 떠나면 불러오던 코드 요청도 취소한다. (그대로 두면 다른 화면에서 confirm 창이 뜰 수 있다)
  useEffect(() => {
    return () => loadRequest.current?.abort()
  }, [])

  function changeCode(next: string) {
    latestCode.current = next
    saveDraft(next)
  }

  function rememberSaved(saved: string) {
    savedCode.current = saved
    writeSavedCode(nickname, slug, saved)
  }

  async function handleSubmit() {
    // 제출 버튼은 채점 중에도 포커스를 지키려고 aria-disabled로만 막아 둔다(아래). 그래서 채점 중에 누른 것은 여기서 무시한다.
    if (judging) {
      return
    }
    // 렌더링할 때의 code가 아니라 ref에 둔 최신 코드를 보낸다. 붙여 넣자마자 누른 제출도 방금 넣은 코드를 보낸다.
    const submitted = latestCode.current
    if (await judge.submit(submitted)) {
      rememberSaved(submitted)
    }
  }

  async function loadSubmissionCode(id: number) {
    loadRequest.current?.abort()
    const controller = new AbortController()
    loadRequest.current = controller
    setLoadError(null)

    try {
      const submission = await getSubmission(id, controller.signal)
      if (controller.signal.aborted) {
        return
      }
      const current = latestCode.current
      // 빈 편집기나 처음 코드, 이미 제출했거나 불러온 코드는 바꿔도 잃을 것이 없다.
      const hasUnsavedEdits = current.trim() !== '' && current !== STARTER_CODE && current !== savedCode.current
      if (current !== submission.code && hasUnsavedEdits && !window.confirm(REPLACE_CONFIRM_MESSAGE)) {
        return
      }
      changeCode(submission.code)
      rememberSaved(submission.code)
      setLoadNotice(`${formatDateTime(submission.submittedAt)}에 제출한 코드를 불러왔어요.`)
      // 컴파일 에러 내용처럼 새로고침하면 사라지는 채점 결과도 결과 상자에 다시 보여 준다.
      if (submission.status === 'DONE') {
        judge.show(submission)
      }
    } catch (error) {
      if (!controller.signal.aborted) {
        setLoadNotice(null)
        setLoadError(toApiError(error).detail)
      }
    }
  }

  return (
    <section className="workspace" aria-labelledby="workspace-title">
      <div className="workspace-header">
        <h2 id="workspace-title" className="section-title">
          코드
        </h2>
        <span className="muted">Java · 초안은 이 브라우저에 자동으로 저장돼요</span>
      </div>

      <div className="code-editor">
        <Suspense fallback={<p className="editor-loading">편집기를 불러오는 중…</p>}>
          <CodeEditor value={code} onChange={changeCode} />
        </Suspense>
      </div>

      {/* disabled 대신 aria-disabled로 막는다. 포커스가 있는 버튼이 disabled가 되면 포커스를 잃고 페이지 맨 앞(body)으로
          튀어서, 키보드로 제출할 때마다 제자리를 잃는다. aria-disabled는 포커스를 그대로 두고, 화면 읽기 프로그램에는
          "사용할 수 없음"으로 알린다. 누른 것을 무시하는 일은 handleSubmit이 한다. */}
      <div className="submit-row">
        <button type="button" className="button button-primary" onClick={handleSubmit} aria-disabled={judging}>
          제출
        </button>
      </div>

      <ResultPanel state={judge.state} onRetry={waitFor} />
      <SubmissionHistory history={history} onSelect={loadSubmissionCode} notice={loadNotice} error={loadError} />
    </section>
  )
}
