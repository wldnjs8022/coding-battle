import { memo, useCallback, useEffect, useMemo, useRef, useState } from 'react'
import Markdown from 'react-markdown'
import remarkGfm from 'remark-gfm'
import { toApiError } from '../api/client.ts'
import type { BattleParticipant, BattleView, CreateSubmissionResponse, ProblemDetail } from '../api/types.ts'
import type { ApiState } from '../api/useApi.ts'
import { IconCheck, IconClock, IconFlag, IconList, IconLogo, IconSparkle } from '../components/icons.tsx'
import { ProblemLimits } from '../components/ProblemLimits.tsx'
import { type RailSection, SideRail } from '../components/SideRail.tsx'
import { useSideRailState } from '../components/useSideRailState.ts'
import { LazyCodeEditor } from '../editor/LazyCodeEditor.tsx'
import { useBattleDraft } from '../editor/useDraft.ts'
import { AiHintPanel } from './AiHintPanel.tsx'
import { MyScore, RemainingTime, TimeProgress } from './BattleClock.tsx'
import { HintBox, MySubmissionList, OpponentPanel } from './BattlePanels.tsx'
import { BattleResultBox, type BattleSubmitState } from './BattleResultBox.tsx'
import { formatClock, formatDuration, formatPenalty, hintCountText } from './battleText.ts'
import {
  myAiHint,
  myWrittenHints,
  openingHintEndsBattle,
  type PenaltyBreakdown,
  penaltyBreakdown,
} from './battleView.ts'
import { PenaltyList } from './PenaltyList.tsx'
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

/** 오른쪽 패널(SideRail)의 이름. 패널의 aria-label이자 열린 패널 맨 위의 글이다. */
const RAIL_LABEL = 'AI 힌트와 기록'

/**
 * 대결 중 화면. 맨 위에 현황 띠(남은 시간, 내 점수, 벌점, 상대, 기권), 그 아래 한 줄에 문제 판 | 편집기 판 | 오른쪽 패널.
 * 오른쪽 패널(AI 힌트, 벌점 내역, 기록)은 처음에는 접혀 있다. 넓고 높은 화면(64rem 이상, 40rem 이상 높이)에서는 문서가
 * 스크롤하지 않고 판들이 각자 안에서 스크롤한다. 그보다 작으면 띠, 문제, 편집기, 패널이 위아래로 쌓여 문서처럼 흐른다.
 * 어느 쪽이든 같은 DOM이고 CSS만 다르다(편집기와 힌트 칸이 다시 마운트되지 않는다). 모양은 styles/arena.css.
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
  // AiHintPanel이 AI 힌트의 답을 기다리는 중이라고 알려 왔는지(onWaitingChange). 오른쪽 패널의 AI 칸이 "받는 중"이라고 적는
  // 데만 쓴다. 기다리는지는 AiHintPanel 한 곳에서만 정한다(이 탭의 요청, 서버가 알려 준 요청, 실패 문장을 보여 주는 동안은
  // 따르지 않음). 그래서 문제 판의 표시와 패널의 글이 서로 다르게 말하지 않는다. 바뀔 때만 오고 매초 오지 않는다.
  const [aiPanelWaiting, setAiPanelWaiting] = useState(false)
  const headingRef = useRef<HTMLHeadingElement>(null)
  useFocusIfLost(headingRef)

  const rail = useSideRailState()
  // 오른쪽 패널 AI 칸의 AI 힌트 상자. 칸을 펼쳤을 때만 있다.
  const aiBoxRef = useRef<HTMLDivElement>(null)
  // 패널을 연 뒤 그려질 AI 힌트 상자로 포커스를 옮겨야 하는지(아래 effect가 처리한다)
  const pendingAiFocus = useRef(false)

  const solved = view.me.solved
  const submitting = submit.phase === 'submitting'
  const penalties = useMemo(() => penaltyBreakdown(view, 'me'), [view])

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

  // AI 힌트를 오른쪽 패널의 AI 칸에서 보여 준다(focus = true). "AI 힌트 보기"를 눌렀을 때와, 답이 왔는데 누르던 버튼이 사라져
  // 포커스가 갈 곳을 잃었을 때다. 패널이 닫혀 있거나 칸이 접혀 있으면 열고 펼친 뒤(SideRail은 코드로 열 때 포커스를 옮기지
  // 않는다) AI 힌트 상자로 포커스를 옮긴다. 상자가 이미 그려져 있으면 바로 옮기고, 패널을 이제 열면 패널이 그린 뒤에(아래
  // effect) 옮긴다. 글이 아직 오지 않아 상자가 없으면 옮기지 않는다(나중에 갑자기 끌어가지 않게).
  // 답이 왔을 때 포커스가 편집기 같은 다른 곳에 있으면(focus = false) 대결 중에는 패널을 접어 두므로 닫힌 패널은 열지 않는다.
  // 이미 열려 있으면 AI 칸만 펼친다. 어느 쪽이든 포커스는 옮기지 않고, 도착은 AiHintPanel의 알림 영역이 읽어 주며 문제 판의
  // 받았다는 한 줄과 패널 AI 칸의 배지가 보여 준다. 새로고침한 뒤(이미 받은 힌트)에는 AiHintPanel이 부르지 않는다.
  const { open: railOpen, expanded: railExpanded, onOpenSection } = rail
  const revealAiHint = useCallback(
    (focus: boolean) => {
      if (!focus) {
        if (railOpen) {
          onOpenSection('ai')
        }
        return
      }
      const alreadyShown = railOpen && railExpanded.ai === true
      onOpenSection('ai')
      if (aiBoxRef.current !== null) {
        aiBoxRef.current.focus()
      } else if (!alreadyShown) {
        pendingAiFocus.current = true
      }
    },
    [railOpen, railExpanded, onOpenSection],
  )
  const showAiHint = useCallback(() => revealAiHint(true), [revealAiHint])

  // 패널이 열리거나 AI 칸이 펼쳐진 커밋 뒤에 AI 힌트 상자로 포커스를 옮긴다. 그때 상자가 없으면(글이 아직 없다) 옮기지 않고
  // 깃발만 지운다. 패널 상태가 바뀔 때만 돈다: 답이 온 커밋에서는 AiHintPanel(자식)의 effect가 깃발을 세운 바로 뒤에 이
  // effect가 돌면 안 된다(그때는 패널이 아직 닫혀 있어 상자가 없다). StrictMode가 처음에 두 번 돌려도 깃발이 없어 그대로다.
  useEffect(() => {
    if (pendingAiFocus.current) {
      pendingAiFocus.current = false
      aiBoxRef.current?.focus()
    }
  }, [railOpen, railExpanded])

  const aiHint = myAiHint(view)
  const aiReceived = aiHint !== null || view.me.aiHintUsed
  const aiPenaltySeconds = aiHint?.penaltySeconds ?? view.rules.aiHintPenaltySeconds
  const aiWaiting = !aiReceived && !solved && aiPanelWaiting
  const penaltyCount = penalties.wrong.length + penalties.hints.length
  const submissionCount = view.mySubmissions.length

  // 오른쪽 패널의 칸들. 칸 내용(render)은 패널이 열려 있고 그 칸을 펼쳤을 때만 그린다. 안에는 live 영역을 두지 않는다
  // (기다리는 상태와 도착 알림은 문제 판의 AiHintPanel에, 채점 결과는 편집기 판에 늘 있다).
  const sections: RailSection[] = []
  if (view.rules.aiHintEnabled || aiReceived) {
    sections.push({
      id: 'ai',
      label: 'AI 힌트',
      icon: <IconSparkle />,
      tone: 'violet',
      badge: aiReceived ? shortPenalty(aiPenaltySeconds) : undefined,
      badgeLabel: aiReceived
        ? `받음, 벌점 +${formatDuration(aiPenaltySeconds)}`
        : aiWaiting
          ? '받는 중'
          : '아직 받지 않음',
      render: () =>
        aiHint !== null ? (
          <HintBox hint={aiHint} showPenalty ref={aiBoxRef} />
        ) : (
          <p className="muted arena-rail-note">{aiRailText(aiReceived, aiWaiting, solved)}</p>
        ),
    })
  }
  sections.push({
    id: 'penalties',
    label: '벌점 내역',
    icon: <IconClock />,
    tone: 'amber',
    badge: penaltyCount > 0 ? String(penaltyCount) : undefined,
    badgeLabel: `${penaltyCount}건, 합계 ${formatPenalty(penalties.total)}`,
    render: () => <PenaltyList breakdown={penalties} />,
  })
  sections.push({
    id: 'history',
    label: '기록',
    icon: <IconList />,
    tone: 'neutral',
    badge: submissionCount > 0 ? String(submissionCount) : undefined,
    badgeLabel: submissionCount > 0 ? `내 제출 ${submissionCount}번` : '아직 제출 없음',
    render: () => (
      <>
        <MySubmissionList view={view} headingLevel={3} />
        <OpponentPanel view={view} headingLevel={3} />
      </>
    ),
  })

  return (
    <div className="app-page arena">
      <BattleBar view={view} offsetMs={offsetMs} penalties={penalties} onForfeit={onForfeit} />

      {/* 넓은 화면에서는 이 판이 안에서 스크롤한다. 키보드로도 스크롤할 수 있게 탭으로 들어올 수 있다(이름은 문제 제목). */}
      <article className="pane arena-problem" aria-labelledby="battle-problem-title" tabIndex={0}>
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
        <HintPanel
          view={view}
          offsetMs={offsetMs}
          onOpenHint={onOpenHint}
          onRequestAiHint={requestAiHint}
          onRefresh={onRefresh}
          onAiHintArrived={revealAiHint}
          onShowAiHint={showAiHint}
          onAiWaitingChange={setAiPanelWaiting}
        />
      </article>

      <section className="workspace pane pane-sunken arena-editor" aria-labelledby="battle-code-title">
        <div className="pane-header arena-editor-header">
          <div className="arena-editor-title">
            <h2 id="battle-code-title" className="pane-title">
              코드
            </h2>
            <span className="arena-file-tab">
              <IconLogo size={14} />
              Main.java
            </span>
          </div>
          <span className="arena-editor-caption">
            <IconCheck size={13} strokeWidth={2.2} />
            Java · 이 대결의 코드는 이 브라우저에 자동으로 저장돼요
          </span>
        </div>
        <div className="code-editor">
          <LazyCodeEditor value={code} onChange={changeCode} />
        </div>
        {/* disabled 대신 aria-disabled로 막는다. 포커스가 있는 버튼이 disabled가 되면 포커스가 페이지 맨 앞으로 튄다.
            대결은 제출 수에 제한이 없어서, 앞 제출의 채점을 기다리지 않고 다시 낼 수 있다. 맞힌 뒤에는 낼 수 없다. */}
        <div className="pane-footer arena-editor-footer">
          <BattleResultBox view={view} submit={submit} messages={messages} loadMessage={loadMessage} />
          <div className="arena-submit">
            {solved && <span className="verdict-ac submit-note">맞혔어요! 상대를 기다리는 중이에요.</span>}
            <button
              type="button"
              className="button button-primary arena-submit-button"
              onClick={handleSubmit}
              aria-disabled={submitting || solved}
            >
              제출
            </button>
          </div>
        </div>
      </section>

      <SideRail label={RAIL_LABEL} sections={sections} {...rail} />
    </div>
  )
}

/** 접힌 줄의 AI 칸 배지 "+10"(분). 분으로 나누어떨어지지 않으면 "+1:30"처럼. */
function shortPenalty(seconds: number): string {
  return seconds % 60 === 0 ? `+${seconds / 60}` : formatPenalty(seconds)
}

/** 오른쪽 패널 AI 칸에서 힌트 글이 없을 때의 한 줄. 바뀌어도 읽어 주지 않는다(live 영역이 아니다). */
function aiRailText(received: boolean, waiting: boolean, solved: boolean): string {
  if (received) {
    return 'AI 힌트를 받았어요. 글을 불러오는 중이에요.'
  }
  if (waiting) {
    return '받는 중이에요. 문제 아래 힌트에서 기다린 시간을 볼 수 있어요.'
  }
  if (solved) {
    return 'AI 힌트를 받지 않고 맞혔어요.'
  }
  return '아직 받지 않았어요. 글 힌트를 모두 열면 문제 아래 힌트에서 받을 수 있어요.'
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
  penalties: PenaltyBreakdown
  onForfeit: () => Promise<void>
}

/**
 * 현황 띠: 남은 시간(지난 시간 막대), 내 점수, 벌점, 상대 요약, 기권 버튼. 칸은 좁으면 다음 줄로 넘어간다.
 * 1초마다 바뀌는 칸은 그 칸의 작은 컴포넌트(BattleClock.tsx)만 다시 그린다. 벌점 칸은 소식이 올 때만 바뀐다.
 */
function BattleBar({ view, offsetMs, penalties, onForfeit }: BattleBarProps) {
  const startsAtMs = view.startsAt === null ? 0 : Date.parse(view.startsAt)
  const endsAtMs = view.endsAt === null ? 0 : Date.parse(view.endsAt)
  return (
    <section className="battle-bar stat-strip" aria-label="대결 현황">
      <div className="stat arena-stat-time">
        <RemainingTime startsAtMs={startsAtMs} endsAtMs={endsAtMs} offsetMs={offsetMs} />
        <TimeProgress startsAtMs={startsAtMs} endsAtMs={endsAtMs} offsetMs={offsetMs} />
      </div>
      <div className="stat arena-stat-score">
        <MyScore view={view} participant={view.me} offsetMs={offsetMs} />
      </div>
      <PenaltyStat breakdown={penalties} />
      {view.opponent !== null && <OpponentStat opponent={view.opponent} />}
      <ForfeitButton onForfeit={onForfeit} />
    </section>
  )
}

/**
 * 벌점 칸: 합계 "+25:00", 종류별로 나눈 6px 막대(장식), 글로 쓴 내역 "틀린 제출 5분 · 힌트 10분 · AI 10분".
 * 값은 penaltyBreakdown이 정한다(점수 계산과 같다). 막대의 칸 색은 오른쪽 패널 벌점 내역의 점 색과 같다.
 */
function PenaltyStat({ breakdown }: { breakdown: PenaltyBreakdown }) {
  const { wrongTotal, writtenHintTotal, aiTotal, total } = breakdown
  const parts: string[] = []
  if (wrongTotal > 0) {
    parts.push(`틀린 제출 ${formatDuration(wrongTotal)}`)
  }
  if (writtenHintTotal > 0) {
    parts.push(`힌트 ${formatDuration(writtenHintTotal)}`)
  }
  if (aiTotal > 0) {
    parts.push(`AI ${formatDuration(aiTotal)}`)
  }
  const countedHints = breakdown.hints.filter((row) => row.counted && row.penaltySeconds > 0)
  return (
    <div className="stat arena-stat-penalty">
      <span className="stat-label">벌점</span>
      <span className="stat-value">{formatPenalty(total)}</span>
      <span className="arena-penalty-bar" aria-hidden="true">
        {wrongTotal > 0 && <span className="is-wrong" style={{ flexGrow: wrongTotal }} />}
        {countedHints.map((row) => (
          <span
            key={row.level}
            className={row.ai ? 'is-ai' : row.level === 1 ? 'is-hint1' : 'is-hint2'}
            style={{ flexGrow: row.penaltySeconds }}
          />
        ))}
      </span>
      <span className="stat-note">{parts.length === 0 ? '아직 없어요' : parts.join(' · ')}</span>
    </div>
  )
}

/** 상대 칸: 이니셜, "상대 · 닉네임", 풀이 중(또는 맞힌 점수), 틀린 제출과 힌트 수. */
function OpponentStat({ opponent }: { opponent: BattleParticipant }) {
  const score = opponent.solved ? opponent.scoreSeconds : null
  return (
    <div className="stat arena-stat-opponent">
      <span className="avatar" aria-hidden="true">
        {(Array.from(opponent.nickname)[0] ?? '?').toUpperCase()}
      </span>
      <span className="stat-label arena-opponent-name">상대 · {opponent.nickname}</span>
      {score !== null ? (
        <span className="chip chip-success">
          <IconCheck size={12} strokeWidth={2.4} />
          {formatClock(score)}
        </span>
      ) : (
        <span className="chip chip-success">풀이 중</span>
      )}
      <span className="stat-note">
        {score !== null ? '맞혔어요' : `틀린 제출 ${opponent.wrongCount}번 · 힌트 ${hintCountText(opponent)}`}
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
    <div className="stat arena-stat-action">
      <button type="button" className="button button-danger button-small" onClick={forfeit} aria-disabled={busy}>
        <IconFlag size={14} />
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
  /** AI 힌트의 글이 왔다(AiHintPanel의 onAiHintArrived). */
  onAiHintArrived: (focusLost: boolean) => void
  /** "AI 힌트 보기"(AiHintPanel의 onShowAiHint). */
  onShowAiHint: () => void
  /** AI 힌트의 답을 기다리는 중인지가 바뀌었다(AiHintPanel의 onWaitingChange). */
  onAiWaitingChange: (waiting: boolean) => void
}

/**
 * 힌트. 글 힌트(1, 2단계)는 여기서, 5단계에서 더한 AI 힌트는 그 아래 AiHintPanel이 맡는다(받은 AI 힌트의 글은 오른쪽 패널).
 * 글 힌트는 열기 전에 벌점을 보여 주고 한 번 더 묻는다. 연 힌트의 글은 마크다운으로 보여 준다.
 * 1단계부터 차례로 연다. 맞힌 뒤에는 열 수 없다(서버도 ALREADY_SOLVED로 거절한다).
 * 상대가 이미 맞혔으면 힌트의 벌점 때문에 대결이 그 자리에서 끝나고 질 수 있다(조기 종료). 그때는 묻는 말이 그렇게
 * 된다고 알린다.
 */
function HintPanel({
  view,
  offsetMs,
  onOpenHint,
  onRequestAiHint,
  onRefresh,
  onAiHintArrived,
  onShowAiHint,
  onAiWaitingChange,
}: HintPanelProps) {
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
    <section className="arena-hints" aria-labelledby="hint-title">
      <h2 id="hint-title" className="arena-label">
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
      <AiHintPanel
        view={view}
        offsetMs={offsetMs}
        onRequest={onRequestAiHint}
        onRefresh={onRefresh}
        onAiHintArrived={onAiHintArrived}
        onShowAiHint={onShowAiHint}
        onWaitingChange={onAiWaitingChange}
      />
    </section>
  )
}
