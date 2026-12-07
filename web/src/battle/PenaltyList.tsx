import { testCaseLabel, VERDICT_LABELS } from '../submission/labels.ts'
import { formatClock, formatPenalty } from './battleText.ts'
import type { HintPenaltyRow, PenaltyBreakdown } from './battleView.ts'

/** 줄 앞 점의 색 클래스. 현황 띠의 벌점 막대에서 같은 종류의 칸과 같은 색이다(장식, 글자가 종류를 말한다). */
function hintDotClass(row: HintPenaltyRow): string {
  if (row.ai) {
    return 'penalty-dot is-ai'
  }
  return row.level === 1 ? 'penalty-dot is-hint1' : 'penalty-dot is-hint2'
}

/**
 * 벌점 내역(오른쪽 패널의 "벌점 내역" 칸). 점수에 드는 틀린 제출을 오래된 것부터("05:12 틀렸습니다 · 2번 테스트 +5:00"),
 * 그다음 연 힌트를 단계 순서로("1단계 힌트 +3:00", "AI 힌트 +10:00")적고, 아래에 합계를 적는다. 값은 battleView.ts의
 * penaltyBreakdown이 정한다(합계는 점수 계산과 같다).
 * 힌트를 연 시각은 서버가 보내지 않아서 힌트 줄에는 시각이 없다. 맞힌 뒤에 연 힌트(점수에 들지 않았다)는 줄에 "맞힌 뒤"라고 적는다.
 * 소식이 올 때마다 다시 그려지지만 live 영역이 아니다(오른쪽 패널 안에는 live 영역을 두지 않는다).
 */
export function PenaltyList({ breakdown }: { breakdown: PenaltyBreakdown }) {
  const { wrong, hints, total, note } = breakdown
  if (wrong.length === 0 && hints.length === 0 && total === 0) {
    return <p className="muted penalty-empty">아직 벌점이 없어요.</p>
  }
  return (
    <div className="penalty-list">
      <ol className="penalty-rows">
        {wrong.map((row) => (
          <li key={`wrong-${row.submissionId}`} className="penalty-row">
            <span className="penalty-dot is-wrong" aria-hidden="true" />
            <span className="penalty-what">
              <span className="penalty-time">
                <span className="visually-hidden">시작 후 </span>
                {row.elapsedSeconds === null ? '--:--' : formatClock(row.elapsedSeconds)}
              </span>{' '}
              {VERDICT_LABELS[row.verdict]}
              {row.failedCase !== null && ` · ${testCaseLabel(row.failedCase)}`}
            </span>
            <span className="penalty-amount">{formatPenalty(row.penaltySeconds)}</span>
          </li>
        ))}
        {hints.map((row) => (
          <li key={`hint-${row.level}`} className={row.counted ? 'penalty-row' : 'penalty-row is-excluded'}>
            <span className={hintDotClass(row)} aria-hidden="true" />
            <span className="penalty-what">
              {row.ai ? 'AI 힌트' : `${row.level}단계 힌트`}
              {!row.counted && (
                <>
                  {' '}
                  <span className="chip chip-outline penalty-excluded">맞힌 뒤</span>
                </>
              )}
            </span>
            <span className="penalty-amount">{formatPenalty(row.penaltySeconds)}</span>
          </li>
        ))}
      </ol>
      <p className="penalty-total">
        <span>합계</span>
        <span className="penalty-amount">{formatPenalty(total)}</span>
      </p>
      {(hints.length > 0 || note !== null) && (
        <p className="muted penalty-note">
          {hints.length > 0 && '힌트를 연 시각은 서버가 알려 주지 않아서 단계 순서로 적었어요.'}
          {hints.length > 0 && note !== null && ' '}
          {note}
        </p>
      )}
    </div>
  )
}
