import type { Ref } from 'react'
import Markdown from 'react-markdown'
import remarkGfm from 'remark-gfm'
import type { BattleHint, BattleView, OpponentSubmission } from '../api/types.ts'
import { STATUS_LABELS, testCaseLabel, VERDICT_LABELS, verdictClassName } from '../submission/labels.ts'
import { formatClock, formatDuration, solvedText } from './battleText.ts'
import { secondsSinceStart } from './battleView.ts'

// 대결 중, 시간이 끝난 뒤, 결과 화면이 함께 쓰는 목록과 상대 정보, 내가 연 힌트.

/** 제출 한 줄의 앞머리. 대결이 시작된 뒤 지난 시간("05:12")이다. 화면 읽기 프로그램에는 "시작 후 05:12"로 읽힌다. */
function ElapsedTime({ view, submittedAt }: { view: BattleView; submittedAt: string }) {
  const elapsed = secondsSinceStart(view, submittedAt)
  return (
    <time className="history-time battle-elapsed" dateTime={submittedAt}>
      <span className="visually-hidden">시작 후 </span>
      {elapsed === null ? '--:--' : formatClock(elapsed)}
    </time>
  )
}

/** 판정이 나왔으면 판정을(색과 함께), 아직이면 진행 상태를 보여 준다. */
function SubmissionResult({ submission }: { submission: OpponentSubmission }) {
  if (submission.verdict !== null) {
    return (
      <span className={`history-result ${verdictClassName(submission.verdict)}`}>
        {VERDICT_LABELS[submission.verdict]}
      </span>
    )
  }
  return <span className="history-result muted">{STATUS_LABELS[submission.status]}</span>
}

interface HintBoxProps {
  hint: BattleHint
  /** 제목 옆에 이 힌트의 벌점을 보여 줄지. 결과 화면에서는 점수 표와 그 아래 설명이 대신한다. */
  showPenalty: boolean
  /** 대결 화면이 방금 연 힌트로 포커스를 옮길 때 쓴다(tabIndex={-1}). */
  ref?: Ref<HTMLDivElement>
}

/**
 * 내가 연 힌트 하나. 대결 화면의 힌트 칸과 결과 화면이 함께 쓴다. 글은 마크다운으로 보여 주고, 글 안의 HTML 태그는
 * 그리지 않고 글자로 보여 준다(react-markdown 기본 동작).
 */
export function HintBox({ hint, showPenalty, ref }: HintBoxProps) {
  return (
    <div className="hint-box" ref={ref} tabIndex={-1}>
      <h3 className="hint-title">
        {hint.level}단계 힌트
        {showPenalty && <span className="muted"> (벌점 +{formatDuration(hint.penaltySeconds)})</span>}
      </h3>
      <div className="markdown hint-text">
        <Markdown remarkPlugins={[remarkGfm]}>{hint.text}</Markdown>
      </div>
    </div>
  )
}

/** 내 대결 제출 목록. 새것부터 보여 준다. */
export function MySubmissionList({ view, headingLevel = 2 }: { view: BattleView; headingLevel?: 2 | 3 }) {
  const Heading = headingLevel === 2 ? 'h2' : 'h3'
  const submissions = [...view.mySubmissions].reverse()
  return (
    <section aria-labelledby="my-submissions-title">
      <Heading id="my-submissions-title" className="section-title">
        내 제출
      </Heading>
      {submissions.length === 0 ? (
        <p className="muted">아직 제출하지 않았어요.</p>
      ) : (
        <ul className="history-list">
          {submissions.map((submission) => (
            <li key={submission.id} className="history-item battle-history-item">
              <ElapsedTime view={view} submittedAt={submission.submittedAt} />
              <SubmissionResult submission={submission} />
              {submission.failedCase !== null && <span>{testCaseLabel(submission.failedCase)}</span>}
              {submission.timeMs !== null && <span className="history-time-ms">{submission.timeMs}ms</span>}
            </li>
          ))}
        </ul>
      )}
    </section>
  )
}

/**
 * 상대의 상태와 제출 목록. 상대의 코드, 실패한 테스트, 실행 시간은 서버가 보내지 않으므로 판정만 보인다.
 * 소식이 올 때마다 바뀌지만 여기는 live 영역이 아니다. 상대의 소식은 방 화면의 알림(BattleAnnouncer)이 한 번씩 읽어 준다.
 */
export function OpponentPanel({ view, headingLevel = 2 }: { view: BattleView; headingLevel?: 2 | 3 }) {
  const Heading = headingLevel === 2 ? 'h2' : 'h3'
  const { opponent } = view
  if (opponent === null) {
    return null
  }
  const submissions = [...view.opponentSubmissions].reverse()
  return (
    <section aria-labelledby="opponent-title" className="opponent-panel">
      <Heading id="opponent-title" className="section-title">
        상대 · {opponent.nickname}
      </Heading>
      <p className={opponent.solved ? 'opponent-state verdict-ac' : 'opponent-state'}>{solvedText(opponent)}</p>
      <p className="muted opponent-counts">
        틀린 제출 {opponent.wrongCount}번 · 힌트 {opponent.hintsUsed}개
      </p>
      {submissions.length === 0 ? (
        <p className="muted">아직 제출하지 않았어요.</p>
      ) : (
        <ul className="history-list">
          {submissions.map((submission) => (
            <li key={submission.id} className="history-item battle-history-item">
              <ElapsedTime view={view} submittedAt={submission.submittedAt} />
              <SubmissionResult submission={submission} />
            </li>
          ))}
        </ul>
      )}
    </section>
  )
}
