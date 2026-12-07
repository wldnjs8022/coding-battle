import type { BattleView, OpponentSubmission } from '../api/types.ts'
import { STATUS_LABELS, testCaseLabel, VERDICT_LABELS, verdictClassName } from '../submission/labels.ts'
import { formatClock, hintCountText, solvedText } from './battleText.ts'
import { secondsSinceStart } from './battleView.ts'

export { HintBox } from './HintBox.tsx'

// 대결 중, 시간이 끝난 뒤, 결과 화면이 함께 쓰는 목록과 상대 정보. 내가 연 힌트(HintBox)는 연습 화면도 쓴다. 연습 화면이
// 이 파일을 불러오면 이 파일의 나머지(목록, 상대)와 대결 방에서만 쓰는 battleText, battleView가 처음 받는 청크에 딸려 오므로
// HintBox.tsx에 따로 둔다. 여기서 다시 내보내는 것은 대결 코드의 import를 그대로 두려는 것이고, 연습 화면은 HintBox.tsx에서
// 바로 불러온다.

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
        틀린 제출 {opponent.wrongCount}번 · 힌트 {hintCountText(opponent)}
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
