import { memo, useEffect, useRef, useState } from 'react'
import Markdown from 'react-markdown'
import remarkGfm from 'remark-gfm'
import { toApiError } from '../api/client.ts'
import type { BattleParticipant, BattleView, CreateSubmissionResponse, ProblemDetail } from '../api/types.ts'
import type { ApiState } from '../api/useApi.ts'
import { ProblemLimits } from '../components/ProblemLimits.tsx'
import { LazyCodeEditor } from '../editor/LazyCodeEditor.tsx'
import { useBattleDraft } from '../editor/useDraft.ts'
import { AiHintPanel } from './AiHintPanel.tsx'
import { MyScore, RemainingTime } from './BattleClock.tsx'
import { HintBox, MySubmissionList, OpponentPanel } from './BattlePanels.tsx'
import { BattleResultBox, type BattleSubmitState } from './BattleResultBox.tsx'
import { formatClock, formatDuration, hintCountText } from './battleText.ts'
import { myWrittenHints, openingHintEndsBattle } from './battleView.ts'
import { useFocusIfLost } from './useFocusIfLost.ts'
import { readServerNow } from './useServerNow.ts'

interface BattleArenaProps {
  view: BattleView
  offsetMs: number
  /** 문제 본문. 카운트다운 동안 미리 받기 시작한다(BattleRoomPage). */
  problem: ApiState<ProblemDetail>
  nickname: string
  messages: Readonly<Record<number, string | null>>
  onSubmit: (code: string) => Promise<CreateSubmissionResponse>
  onOpenHint: () => Promise<void>
  /** AI 힌트를 요청한다(5단계). AI가 답할 때까지 끝나지 않는다. 그동안에도 이 화면의 다른 일은 그대로 된다. */
  onRequestAiHint: (code: string) => Promise<void>
  onForfeit: () => Promise<void>
  /** 뷰를 서버에서 다시 받는다. */
  onRefresh: () => void
  loadMessage: (submissionId: number, signal: AbortSignal) => Promise<void>
}

/**
 * 대결 중 화면. 위에 남은 시간과 점수 막대, 그 아래 왼쪽에 문제 본문, 오른쪽에 편집기와 결과, 힌트, 제출 목록, 상대.
 * 좁은 화면에서는 위아래로 쌓는다(문제 화면과 같은 .problem-page).
 */
export function BattleArena(props: BattleArenaProps) {
  const {
    view,
    offsetMs,
    problem,
    nickname,
    messages,
    onSubmit,
    onOpenHint,
    onRequestAiHint,
    onForfeit,
    onRefresh,
    loadMessage,
  } = props
  // 대결의 코드는 대결마다 따로 저장한다(useDraft.ts). 이 화면은 대결마다 새로 마운트된다(BattleRoomPage의 key).
  const [code, saveDraft] = useBattleDraft(nickname, view.id)
  // await 뒤에서 code 변수를 읽으면 클릭했을 때의 값이다. 붙여 넣자마자 누른 제출도 방금 넣은 코드를 보내도록 ref에 둔다.
  const latestCode = useRef(code)
  const [submit, setSubmit] = useState<BattleSubmitState>({ phase: 'idle' })
  const headingRef = useRef<HTMLHeadingElement>(null)
  useFocusIfLost(headingRef)

  const solved = view.me.solved
  const submitting = submit.phase === 'submitting'

  function changeCode(next: string) {
    latestCode.current = next
    saveDraft(next)
  }

  async function handleSubmit() {
    // 버튼은 포커스를 지키려고 aria-disabled로만 막아 둔다. 그래서 막힌 동안 누른 것은 여기서 무시한다.
    if (submitting || solved) {
      return
    }
    setSubmit({ phase: 'submitting' })
    try {
      const created = await onSubmit(latestCode.current)
      setSubmit({ phase: 'sent', id: created.id })
    } catch (error) {
      setSubmit({ phase: 'failed', error: toApiError(error) })
    }
  }

  /** AI 힌트를 요청한다. 묻는 창을 닫은 뒤에 부르므로, 그때 편집기에 있는 코드(제출과 같은 ref)를 보낸다. */
  function requestAiHint(): Promise<void> {
    return onRequestAiHint(latestCode.current)
  }

  return (
    <div className="battle-arena">
      <BattleBar view={view} offsetMs={offsetMs} onForfeit={onForfeit} />

      <div className="problem-page">
        <article aria-labelledby="battle-problem-title">
          <h1 id="battle-problem-title" ref={headingRef} tabIndex={-1}>
            {view.problem.title}
          </h1>
          <ProblemLimits timeLimitMs={view.problem.timeLimitMs} memoryMb={view.problem.memoryMb} />
          {problem.status === 'loading' && (
            <p className="muted" role="status">
              문제를 불러오는 중…
            </p>
          )}
          {problem.status === 'error' && (
            <p className="error-box" role="alert">
              {problem.error.detail}
            </p>
          )}
          {problem.status === 'success' && <ProblemStatement markdown={problem.data.statementMd} />}
        </article>

        <section className="workspace" aria-labelledby="battle-code-title">
          <div className="workspace-header">
            <h2 id="battle-code-title" className="section-title">
              코드
            </h2>
            <span className="muted">Java · 이 대결의 코드는 이 브라우저에 자동으로 저장돼요</span>
          </div>
          <div className="code-editor">
            <LazyCodeEditor value={code} onChange={changeCode} />
          </div>
          {/* disabled 대신 aria-disabled로 막는다. 포커스가 있는 버튼이 disabled가 되면 포커스가 페이지 맨 앞으로 튄다.
              대결은 제출 수에 제한이 없어서, 앞 제출의 채점을 기다리지 않고 다시 낼 수 있다. 맞힌 뒤에는 낼 수 없다. */}
          <div className="submit-row">
            {solved && <span className="verdict-ac submit-note">맞혔어요! 상대를 기다리는 중이에요.</span>}
            <button
              type="button"
              className="button button-primary"
              onClick={handleSubmit}
              aria-disabled={submitting || solved}
            >
              제출
            </button>
          </div>
          <BattleResultBox view={view} submit={submit} messages={messages} loadMessage={loadMessage} />
          <HintPanel
            view={view}
            offsetMs={offsetMs}
            onOpenHint={onOpenHint}
            onRequestAiHint={requestAiHint}
            onRefresh={onRefresh}
          />
          <MySubmissionList view={view} />
          <OpponentPanel view={view} />
        </section>
      </div>
    </div>
  )
}

/**
 * 문제 본문. 대결 화면은 소식이 올 때마다 다시 그려지는데, 본문은 바뀌지 않으므로 memo로 다시 그리지 않는다.
 * 본문의 HTML 태그는 그리지 않고 글자로 보여 준다(react-markdown 기본 동작).
 */
const ProblemStatement = memo(function ProblemStatement({ markdown }: { markdown: string }) {
  return (
    <div className="markdown">
      <Markdown remarkPlugins={[remarkGfm]}>{markdown}</Markdown>
    </div>
  )
})

interface BattleBarProps {
  view: BattleView
  offsetMs: number
  onForfeit: () => Promise<void>
}

/** 남은 시간, 내 점수, 상대 요약, 기권 버튼. 넓은 화면에서는 스크롤해도 위에 붙어 있다. */
function BattleBar({ view, offsetMs, onForfeit }: BattleBarProps) {
  const startsAtMs = view.startsAt === null ? 0 : Date.parse(view.startsAt)
  const endsAtMs = view.endsAt === null ? 0 : Date.parse(view.endsAt)
  return (
    <section className="battle-bar" aria-label="대결 현황">
      <RemainingTime startsAtMs={startsAtMs} endsAtMs={endsAtMs} offsetMs={offsetMs} />
      <MyScore view={view} participant={view.me} offsetMs={offsetMs} />
      {view.opponent !== null && <OpponentStat opponent={view.opponent} />}
      <ForfeitButton onForfeit={onForfeit} />
    </section>
  )
}

function OpponentStat({ opponent }: { opponent: BattleParticipant }) {
  const solved = opponent.solved && opponent.scoreSeconds !== null
  return (
    <div className="battle-stat">
      <span className="battle-stat-label">상대 · {opponent.nickname}</span>
      <span className={solved ? 'battle-stat-value verdict-ac' : 'battle-stat-value'}>
        {solved && opponent.scoreSeconds !== null ? formatClock(opponent.scoreSeconds) : '풀이 중'}
      </span>
      <span className="battle-stat-note">
        {solved ? '맞혔어요' : `틀린 제출 ${opponent.wrongCount}번 · 힌트 ${hintCountText(opponent)}`}
      </span>
    </div>
  )
}

const FORFEIT_CONFIRM_MESSAGE = '기권하면 상대가 이겨요. 기권할까요?'

function ForfeitButton({ onForfeit }: { onForfeit: () => Promise<void> }) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  async function forfeit() {
    if (busy || !window.confirm(FORFEIT_CONFIRM_MESSAGE)) {
      return
    }
    setBusy(true)
    setError(null)
    try {
      // 성공하면 결과 화면으로 바뀌면서 이 버튼이 사라진다.
      await onForfeit()
    } catch (caught) {
      setError(toApiError(caught).detail)
      setBusy(false)
    }
  }

  return (
    <div className="battle-bar-action">
      <button type="button" className="button button-secondary" onClick={forfeit} aria-disabled={busy}>
        기권
      </button>
      {error !== null && (
        <p className="field-error" role="alert">
          {error}
        </p>
      )}
    </div>
  )
}

interface HintPanelProps {
  view: BattleView
  offsetMs: number
  onOpenHint: () => Promise<void>
  /** AI 힌트를 요청한다. 편집기의 지금 코드를 함께 보낸다. */
  onRequestAiHint: () => Promise<void>
  onRefresh: () => void
}

/**
 * 힌트. 글 힌트(1, 2단계)는 여기서, 5단계에서 더한 AI 힌트는 그 아래 AiHintPanel이 맡는다.
 * 글 힌트는 열기 전에 벌점을 보여 주고 한 번 더 묻는다. 연 힌트의 글은 마크다운으로 보여 준다.
 * 1단계부터 차례로 연다. 맞힌 뒤에는 열 수 없다(서버도 ALREADY_SOLVED로 거절한다).
 * 상대가 이미 맞혔으면 힌트의 벌점 때문에 대결이 그 자리에서 끝나고 질 수 있다(조기 종료). 그때는 묻는 말이 그렇게
 * 된다고 알린다.
 */
function HintPanel({ view, offsetMs, onOpenHint, onRequestAiHint, onRefresh }: HintPanelProps) {
  const [opening, setOpening] = useState(false)
  const [error, setError] = useState<string | null>(null)
  // 힌트를 연 직후에만 새 힌트로 포커스를 옮긴다. 마지막 힌트를 열면 버튼이 사라져 포커스가 갈 곳을 잃기 때문이다.
  const justOpened = useRef(false)
  const lastHintRef = useRef<HTMLDivElement>(null)
  const { rules, me } = view
  const writtenHints = myWrittenHints(view)
  const nextLevel = writtenHints.length + 1
  const nextPenalty = rules.hintPenaltySeconds.at(nextLevel - 1)
  const canOpen = !me.solved && nextLevel <= rules.hintCount && nextPenalty !== undefined

  useEffect(() => {
    if (justOpened.current) {
      justOpened.current = false
      lastHintRef.current?.focus()
    }
  }, [writtenHints.length])

  /** serverNowMs(서버 시각의 어림값)에 열면 대결이 바로 끝나고 지는 경우의 묻는 말. 그런 경우가 아니면 null. */
  function endingQuestion(penaltySeconds: number, serverNowMs: number): string | null {
    const opponentScore = view.opponent?.scoreSeconds ?? null
    if (opponentScore === null || !openingHintEndsBattle(view, serverNowMs, penaltySeconds)) {
      return null
    }
    return (
      `상대가 이미 맞혔어요(점수 ${formatClock(opponentScore)}). ${nextLevel}단계 힌트를 열면 벌점(+${formatDuration(penaltySeconds)})이 ` +
      '더해져서 지금 맞혀도 상대보다 점수가 낮아질 수 없어요. 그래서 열자마자 대결이 끝나고 져요. ' +
      '힌트 글은 결과 화면에서 볼 수 있어요. 그래도 열까요?'
    )
  }

  async function open() {
    if (opening || nextPenalty === undefined) {
      return
    }
    const ending = endingQuestion(nextPenalty, readServerNow(offsetMs))
    const question = ending ?? `${nextLevel}단계 힌트를 열면 점수에 벌점(+${formatDuration(nextPenalty)})이 더해져요. 열까요?`
    if (!window.confirm(question)) {
      return
    }
    // 묻는 창이 떠 있는 동안에도 시간은 흐른다. 그사이 열자마자 끝나는 때가 됐으면 그렇다고 한 번 더 묻는다.
    if (ending === null) {
      const lateEnding = endingQuestion(nextPenalty, readServerNow(offsetMs))
      if (lateEnding !== null && !window.confirm(lateEnding)) {
        return
      }
    }
    setOpening(true)
    setError(null)
    try {
      justOpened.current = true
      await onOpenHint()
    } catch (caught) {
      justOpened.current = false
      setError(toApiError(caught).detail)
    } finally {
      setOpening(false)
    }
  }

  return (
    <section aria-labelledby="hint-title">
      <h2 id="hint-title" className="section-title">
        힌트
      </h2>
      {rules.hintCount === 0 && (
        <p className="muted">{rules.aiHintEnabled ? '이 문제에는 글 힌트가 없어요.' : '이 문제에는 힌트가 없어요.'}</p>
      )}
      {writtenHints.map((hint, index) => (
        <HintBox
          key={hint.level}
          hint={hint}
          showPenalty
          ref={index === writtenHints.length - 1 ? lastHintRef : undefined}
        />
      ))}
      {canOpen && (
        <button type="button" className="button button-secondary" onClick={open} aria-disabled={opening}>
          {nextLevel}단계 힌트 열기 (벌점 +{formatDuration(nextPenalty)})
        </button>
      )}
      {error !== null && (
        <p className="error-box" role="alert">
          {error}
        </p>
      )}
      <AiHintPanel view={view} offsetMs={offsetMs} onRequest={onRequestAiHint} onRefresh={onRefresh} />
    </section>
  )
}
