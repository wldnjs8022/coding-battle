import type { BattleParticipant, BattleView } from '../api/types.ts'
import { formatClock } from './battleText.ts'
import { scoreIfSolvedAt } from './battleView.ts'
import { useServerNow } from './useServerNow.ts'

// 1초마다 바뀌는 숫자들. 각자 자기 시계(useServerNow)를 들고 있어서, 매초 이 작은 컴포넌트만 다시 그려진다.
// 시각은 모두 서버 시계의 어림값(이 컴퓨터 시각 + offsetMs)으로 센다.

/** 남은 시간이 이만큼(초) 이하가 되면 화면 읽기 프로그램에 한 번씩 알린다. 작은 것부터 찾는다. */
const REMAINING_MILESTONES = [60, 300, 600]

interface RemainingTimeProps {
  startsAtMs: number
  endsAtMs: number
  offsetMs: number
}

/**
 * 남은 시간 "27:41". role="timer"는 내용이 바뀌어도 화면 읽기 프로그램이 저절로 읽지 않는다(그 자리에 가면 읽는다).
 * 매초 읽어 주면 다른 소식을 들을 수 없기 때문이다. 대신 10분, 5분, 1분이 남았을 때만 따로 한 번씩 알린다.
 */
export function RemainingTime({ startsAtMs, endsAtMs, offsetMs }: RemainingTimeProps) {
  const now = useServerNow(offsetMs, startsAtMs)
  const remaining = Math.max(0, Math.ceil((endsAtMs - now) / 1000))
  const milestone = REMAINING_MILESTONES.find((seconds) => remaining <= seconds)
  return (
    <div className="battle-stat">
      <span className="battle-stat-label" id="remaining-time-label">
        남은 시간
      </span>
      <span
        className={remaining <= 60 ? 'battle-stat-value is-urgent' : 'battle-stat-value'}
        role="timer"
        aria-labelledby="remaining-time-label"
      >
        {formatClock(remaining)}
      </span>
      {/* 글자가 바뀔 때만 읽는다. 남은 시간이 기준을 지날 때만 문장이 바뀐다. */}
      <p className="visually-hidden" aria-live="polite">
        {milestone === undefined ? '' : `${milestone / 60}분 남았어요.`}
      </p>
    </div>
  )
}

/** 카운트다운의 큰 숫자 "5". 시작 시각이 되면 방 화면이 대결 화면으로 바꾼다. */
export function CountdownNumber({ startsAtMs, offsetMs }: { startsAtMs: number; offsetMs: number }) {
  const now = useServerNow(offsetMs, startsAtMs)
  const seconds = Math.max(0, Math.ceil((startsAtMs - now) / 1000))
  return (
    <p className="countdown-number" role="timer">
      {seconds}
      <span className="visually-hidden">초</span>
    </p>
  )
}

interface ScoreStatProps {
  view: BattleView
  participant: BattleParticipant
  offsetMs: number
}

/**
 * 내 점수. 맞혔으면 서버가 정한 점수를, 아직이면 "지금 맞히면 받을 점수"를 1초마다 늘려 보여 준다.
 * 지금 맞히면 받을 점수는 시간이 지날수록 커지므로 빨리 맞힐수록 좋다는 것을 보여 준다.
 */
export function MyScore({ view, participant, offsetMs }: ScoreStatProps) {
  if (participant.solved && participant.scoreSeconds !== null) {
    return (
      <div className="battle-stat">
        <span className="battle-stat-label">내 점수</span>
        <span className="battle-stat-value verdict-ac">{formatClock(participant.scoreSeconds)}</span>
        <span className="battle-stat-note">맞혔어요</span>
      </div>
    )
  }
  return <ScoreIfSolvedNow view={view} participant={participant} offsetMs={offsetMs} />
}

function ScoreIfSolvedNow({ view, participant, offsetMs }: ScoreStatProps) {
  const startsAtMs = view.startsAt === null ? 0 : Date.parse(view.startsAt)
  const now = useServerNow(offsetMs, startsAtMs)
  return (
    <div className="battle-stat">
      <span className="battle-stat-label">내 점수</span>
      <span className="battle-stat-value">{formatClock(scoreIfSolvedAt(view, participant, now))}</span>
      <span className="battle-stat-note">지금 맞히면</span>
    </div>
  )
}
