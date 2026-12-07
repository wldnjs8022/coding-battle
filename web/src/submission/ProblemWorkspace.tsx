import { useEffect, useRef, useState } from 'react'
import { getSubmission, toApiError } from '../api/client.ts'
import type { SubmissionSummary } from '../api/types.ts'
import { type ApiState, useApi } from '../api/useApi.ts'
import { useAuthState } from '../auth/authStore.ts'
import { IconCheck, IconList, IconLogo } from '../components/icons.tsx'
import { type RailSection, SideRail } from '../components/SideRail.tsx'
import { useSideRailState } from '../components/useSideRailState.ts'
import { LazyCodeEditor } from '../editor/LazyCodeEditor.tsx'
import { readSavedCode, STARTER_CODE, useDraft, writeSavedCode } from '../editor/useDraft.ts'
import { formatDateTime, STATUS_LABELS, VERDICT_LABELS } from './labels.ts'
import { ResultPanel } from './ResultPanel.tsx'
import { SubmissionHistory } from './SubmissionHistory.tsx'
import { useJudge } from './useJudge.ts'

const REPLACE_CONFIRM_MESSAGE = '편집기에 제출하지 않은 코드가 있어요. 이 제출의 코드로 바꿀까요?'

/**
 * 문제 화면의 편집기 쪽: 편집기 판(코드 편집기, 아래 줄의 채점 결과와 제출 버튼)과 오른쪽 패널(내 제출 목록).
 * 둘을 Fragment로 돌려주므로 문제 화면의 grid에서 문제 판 옆의 두 칸이 된다(ProblemDetailPage).
 * 문제마다 새로 마운트해서 써야 한다(key={slug}).
 *
 * 채점 상태(useJudge)와 내 제출 목록 요청(useApi)은 여기에 둔다. 오른쪽 패널은 접혀 있으면 목록을 그리지 않지만
 * (SideRail은 펼친 칸만 그린다) 요청과 채점 뒤 다시 불러오기, 새로고침 뒤 이어서 기다리기는 패널과 상관없이 돈다.
 * 같은 까닭으로 코드 불러오기의 안내와 에러를 읽어 주는 알림 영역도 패널이 아니라 편집기 판의 아래 줄에 늘 그려 둔다.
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
  // 오른쪽 패널. 처음에는 닫혀 있다.
  const rail = useSideRailState()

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

  // 오른쪽 패널의 칸 하나. 내용(render)은 패널이 열려 있고 이 칸을 펼쳤을 때만 그려진다.
  const historySection: RailSection = {
    id: 'history',
    label: '내 제출',
    icon: <IconList />,
    ...historySummary(history),
    render: () => (
      <SubmissionHistory history={history} onSelect={loadSubmissionCode} notice={loadNotice} error={loadError} />
    ),
  }

  return (
    <>
      <section className="pane pane-sunken practice-editor" aria-labelledby="workspace-title">
        {/* 머리 줄: "코드" 제목 + 파일 탭 모양의 "Main.java"(장식, 누르는 것이 아니다) | 저장 안내. 대결 화면의 편집기 판과 같은 모양. */}
        <div className="pane-header practice-editor-header">
          <div className="practice-editor-title">
            <h2 id="workspace-title" className="pane-title">
              코드
            </h2>
            <span className="practice-file-tab">
              <IconLogo size={14} />
              Main.java
            </span>
          </div>
          <span className="muted practice-editor-note">
            <IconCheck size={13} strokeWidth={2.2} />
            Java · 초안은 이 브라우저에 자동으로 저장돼요
          </span>
        </div>

        {/* Monaco는 몇 MB나 돼서 이 화면에 처음 들어올 때 따로 받는다(LazyCodeEditor).
            넓고 높은 화면에서는 판의 남은 높이를 꽉 채운다(styles/practice.css). */}
        <div className="code-editor">
          <LazyCodeEditor value={code} onChange={changeCode} />
        </div>

        {/* 아래 줄: 왼쪽에 채점 결과(늘 그려 두는 aria-live 영역), 오른쪽에 제출. 읽는 순서와 보이는 순서가 같다.
            편집기에서 Tab으로 나오면(Ctrl+M, macOS는 Ctrl+Shift+M을 누른 뒤 Tab) 결과 상자는 Tab으로 들르지 않으므로
            (tabIndex=-1) 바로 제출로 간다. "결과 다시 확인" 버튼이나 스크롤되는 긴 채점 설명이 있을 때만 그 앞에 들른다. */}
        <div className="pane-footer practice-footer">
          <ResultPanel state={judge.state} onRetry={waitFor} />
          {/* 제출 코드 불러오기의 안내와 에러를 읽어 주는 알림 영역. 눈에 보이는 안내와 에러는 오른쪽 패널의 "내 제출" 칸에 있지만,
              그 칸은 펼쳤을 때만 그려지므로(SideRail) 알림 영역은 여기에 늘 그려 둔다(처음부터 있어야 글이 바뀔 때 읽어 준다).
              불러오는 사이 패널을 닫아도 "…에 제출한 코드를 불러왔어요."를 읽어 준다. 눈에서는 숨긴다(absolute라 줄 배치와 상관없다). */}
          <p className="visually-hidden" role="status">
            {loadNotice ?? ''}
          </p>
          <p className="visually-hidden" role="alert">
            {loadError ?? ''}
          </p>
          {/* disabled 대신 aria-disabled로 막는다. 포커스가 있는 버튼이 disabled가 되면 포커스를 잃고 페이지 맨 앞(body)으로
              튀어서, 키보드로 제출할 때마다 제자리를 잃는다. aria-disabled는 포커스를 그대로 두고, 화면 읽기 프로그램에는
              "사용할 수 없음"으로 알린다. 누른 것을 무시하는 일은 handleSubmit이 한다. */}
          <button
            type="button"
            className="button button-primary practice-submit"
            onClick={handleSubmit}
            aria-disabled={judging}
          >
            제출
          </button>
        </div>
      </section>

      <SideRail label="내 제출과 기록" sections={[historySection]} {...rail} />
    </>
  )
}

/**
 * 오른쪽 패널 "내 제출" 칸의 배지(보이는 수)와 요약 한 줄. 요약은 접힌 줄의 버튼 이름과 칸 머리 버튼 이름에도 붙는다
 * (예: "내 제출 펼치기, 3개, 마지막 결과 틀렸습니다"). 목록은 새것부터 최근 20개다.
 */
function historySummary(history: ApiState<SubmissionSummary[]>): Pick<RailSection, 'badge' | 'badgeLabel'> {
  if (history.status === 'loading') {
    return { badgeLabel: '불러오는 중' }
  }
  if (history.status === 'error') {
    return { badgeLabel: '불러오지 못했어요' }
  }
  const latest = history.data.at(0)
  if (latest === undefined) {
    return { badgeLabel: '아직 없어요' }
  }
  const count = history.data.length
  const result = latest.verdict !== null ? VERDICT_LABELS[latest.verdict] : STATUS_LABELS[latest.status]
  return { badge: String(count), badgeLabel: `${count}개, 마지막 결과 ${result}` }
}
