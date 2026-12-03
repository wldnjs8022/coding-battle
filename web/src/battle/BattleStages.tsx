import { useEffect, useRef } from 'react'
import { Link } from 'react-router'
import type { BattleParticipant, BattleView } from '../api/types.ts'
import { CountdownNumber } from './BattleClock.tsx'
import { HintBox, MySubmissionList, OpponentPanel } from './BattlePanels.tsx'
import { finishReasonText, formatClock, formatDuration, hintCountText, resultHeadline } from './battleText.ts'
import { hasPendingSubmission, secondsSinceStart } from './battleView.ts'
import { useFocusIfLost } from './useFocusIfLost.ts'

// 대결 방의 단계별 화면 중 짧은 것들: 카운트다운, 시간이 끝난 뒤, 결과, 닫힌 방. 대기 화면은 WaitingRoom.tsx,
// 대결 중 화면은 BattleArena.tsx에 있다.

/**
 * 시간이 끝난 화면에 들어오고 이만큼 지나면 뷰를 한 번 다시 받는다. 서버는 1초마다 끝났는지 확인하므로, 이때쯤이면
 * FINISHING이나 FINISHED가 돼 있다. 끝났다는 소식(BATTLE_FINISHED)을 놓쳤을 때를 위한 것이다.
 */
const FINISHING_CHECK_DELAY_MS = 2000

/** 둘 다 준비한 뒤 시작 시각까지(IN_PROGRESS, 시작 전) 보여 주는 큰 카운트다운 */
export function CountdownView({ view, offsetMs }: { view: BattleView; offsetMs: number }) {
  const headingRef = useRef<HTMLHeadingElement>(null)
  useFocusIfLost(headingRef)
  const startsAtMs = view.startsAt === null ? 0 : Date.parse(view.startsAt)
  return (
    <div className="battle-narrow battle-countdown">
      <h1 ref={headingRef} tabIndex={-1}>
        곧 시작해요
      </h1>
      <CountdownNumber startsAtMs={startsAtMs} offsetMs={offsetMs} />
      <p className="muted">
        시작하면 문제가 열리고 {formatDuration(view.rules.durationSeconds)} 타이머가 돌아요.
      </p>
    </div>
  )
}

/**
 * 끝나는 시각이 지난 뒤. 서버는 채점 중인 제출이 있으면 FINISHING으로 두고 결과를 기다린다. 서버가 상태를 바꾸기 전
 * (1초마다 확인한다)에도 이 화면을 보여 준다. 대결 중에는 제출할 수 없으니 편집기를 치운다.
 */
export function FinishingView({ view, onRefresh }: { view: BattleView; onRefresh: () => void }) {
  const headingRef = useRef<HTMLHeadingElement>(null)
  useFocusIfLost(headingRef)

  useEffect(() => {
    const timer = window.setTimeout(onRefresh, FINISHING_CHECK_DELAY_MS)
    return () => window.clearTimeout(timer)
  }, [onRefresh])

  const pending = hasPendingSubmission(view)
  return (
    <div className="battle-narrow">
      <h1 ref={headingRef} tabIndex={-1}>
        시간이 끝났어요.
      </h1>
      <p className="notice">
        {pending ? '채점 중인 제출의 결과를 기다리고 있어요.' : '결과를 정리하고 있어요.'}
        {pending && (
          <span className="finishing-hint">
            {' '}
            오래 걸리면 채점 워커(judge-worker)가 켜져 있는지 확인해 주세요.
          </span>
        )}
      </p>
      <div className="battle-columns">
        <MySubmissionList view={view} />
        <OpponentPanel view={view} />
      </div>
    </div>
  )
}

/** 결과 표의 점수 칸. 못 맞혔으면 점수가 없다. */
function scoreCell(participant: BattleParticipant): string {
  return participant.solved && participant.scoreSeconds !== null ? formatClock(participant.scoreSeconds) : '못 맞힘'
}

/** 결과 표의 "맞힌 때" 칸. 시작 후 지난 시간이다. */
function solvedAtCell(view: BattleView, participant: BattleParticipant): string {
  const elapsed = participant.solvedAt === null ? null : secondsSinceStart(view, participant.solvedAt)
  return elapsed === null ? '-' : formatClock(elapsed)
}

/**
 * 대결이 끝난 뒤(FINISHED): 누가 이겼는지, 왜 끝났는지, 두 사람의 점수와 틀린 수, 힌트, 제출 목록, 내가 연 힌트의 글.
 * 힌트 글은 대결 화면에만 있고 연습 화면에서는 볼 수 없다. 상대가 맞힌 뒤에 연 힌트는 그 자리에서 대결을 끝내기도 해서,
 * 벌점을 치르고 연 글을 여기서 다시 읽을 수 있게 한다. AI 힌트도 같다.
 */
export function FinishedView({ view }: { view: BattleView }) {
  const headingRef = useRef<HTMLHeadingElement>(null)
  useFocusIfLost(headingRef)
  const { me, opponent, rules } = view
  const winnerUserId = view.result?.winnerUserId ?? null
  let headlineClass = 'battle-headline'
  if (winnerUserId === me.userId) {
    headlineClass += ' verdict-ac'
  } else if (winnerUserId !== null) {
    headlineClass += ' verdict-fail'
  }
  const players = opponent === null ? [me] : [me, opponent]

  return (
    <div className="battle-narrow">
      <h1 ref={headingRef} tabIndex={-1} className={headlineClass}>
        {resultHeadline(view)}
      </h1>
      <p className="battle-reason">{finishReasonText(view)}</p>

      <div className="score-table-wrap">
        <table className="score-table">
          <caption className="visually-hidden">두 사람의 점수</caption>
          <thead>
            <tr>
              <td />
              {players.map((player) => (
                <th key={player.userId} scope="col">
                  {player.nickname}
                  {player.userId === me.userId && <span className="muted"> (나)</span>}
                  {/* 기권승처럼 못 맞히고 이길 수도 있어서, 점수 칸이 아니라 이름 옆에 표시한다. */}
                  {player.userId === winnerUserId && <span className="badge badge-win">이김</span>}
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            <tr>
              <th scope="row">점수</th>
              {players.map((player) => (
                <td key={player.userId}>{scoreCell(player)}</td>
              ))}
            </tr>
            <tr>
              <th scope="row">맞힌 때</th>
              {players.map((player) => (
                <td key={player.userId}>{solvedAtCell(view, player)}</td>
              ))}
            </tr>
            <tr>
              <th scope="row">틀린 제출</th>
              {players.map((player) => (
                <td key={player.userId}>{player.wrongCount}번</td>
              ))}
            </tr>
            <tr>
              <th scope="row">힌트</th>
              {players.map((player) => (
                <td key={player.userId}>{hintCountText(player)}</td>
              ))}
            </tr>
          </tbody>
        </table>
      </div>
      <p className="field-hint">
        점수 = 맞힐 때까지 걸린 시간 + 틀린 제출마다 {formatDuration(rules.wrongPenaltySeconds)} + 연 힌트의 벌점.
        정답 코드를 낸 뒤에 연 힌트는 들어가지 않아요.
        {players.some((player) => player.aiHintUsed) && ' AI 힌트는 답을 받은 때를 연 때로 쳐요.'} 맞힌 때는 시작한 뒤
        정답 코드를 낸 때까지 지난 시간이에요.
      </p>

      <div className="battle-columns">
        <MySubmissionList view={view} />
        <OpponentPanel view={view} />
      </div>

      {view.myHints.length > 0 && (
        <section className="finished-hints" aria-labelledby="my-hints-title">
          <h2 id="my-hints-title" className="section-title">
            내가 연 힌트
          </h2>
          {view.myHints.map((hint) => (
            <HintBox key={hint.level} hint={hint} showPenalty={false} />
          ))}
        </section>
      )}

      <p className="battle-links">
        <Link to="/battles">대결 로비로</Link>
        <Link to={`/problems/${encodeURIComponent(view.problem.slug)}`}>{view.problem.title} 연습하기</Link>
      </p>
    </div>
  )
}

/** 시작 전에 한 사람이 나가 닫힌 방(CANCELLED) */
export function CancelledView() {
  const headingRef = useRef<HTMLHeadingElement>(null)
  useFocusIfLost(headingRef)
  return (
    <div className="battle-narrow empty-state">
      <h1 ref={headingRef} tabIndex={-1}>
        방이 닫혔어요.
      </h1>
      <p className="muted">시작하기 전에 한 사람이 나가서 방이 닫혔어요.</p>
      <Link to="/battles">대결 로비로 돌아가기</Link>
    </div>
  )
}
