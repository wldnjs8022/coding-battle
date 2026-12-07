import type { BattleParticipant, BattleView } from '../api/types.ts'
import { IconAlert } from '../components/icons.tsx'
import { formatClock } from './battleText.ts'
import { scoreIfSolvedAt } from './battleView.ts'
import { useServerNow } from './useServerNow.ts'

// 1초마다 바뀌는 숫자들. 각자 자기 시계(useServerNow)를 들고 있어서, 매초 이 작은 컴포넌트만 다시 그려진다.
// 시각은 모두 서버 시계의 어림값(이 컴퓨터 시각 + offsetMs)으로 센다.
// 대결 중 화면의 것(RemainingTime, TimeProgress, MyScore)은 현황 띠의 칸(div.stat) 안에 들어가는 조각이다. 칸은 BattleArena가 그린다.

/** 남은 시간이 이만큼(초) 이하가 되면 화면 읽기 프로그램에 한 번씩 알린다. 작은 것부터 찾는다. */
const REMAINING_MILESTONES = [60, 300, 600]

/** 남은 시간이 이만큼(초) 이하면 급하다고 보여 준다(색과 함께 "1분 안" 글자). */
const URGENT_SECONDS = 60

interface RemainingTimeProps {
  startsAtMs: number
  endsAtMs: number
  offsetMs: number
}

/**
 * 남은 시간 "27:41". role="timer"는 내용이 바뀌어도 화면 읽기 프로그램이 저절로 읽지 않는다(그 자리에 가면 읽는다).
 * 매초 읽어 주면 다른 소식을 들을 수 없기 때문이다. 대신 10분, 5분, 1분이 남았을 때만 따로 한 번씩 알린다.
 * 1분도 남지 않으면 숫자를 위험 색으로 바꾸고, 색을 못 보는 사람도 알 수 있게 옆에 경고 그림과 "1분 안"을 적는다.
 */
export function RemainingTime({ startsAtMs, endsAtMs, offsetMs }: RemainingTimeProps) {
  const now = useServerNow(offsetMs, startsAtMs)
  const remaining = Math.max(0, Math.ceil((endsAtMs - now) / 1000))
  const milestone = REMAINING_MILESTONES.find((seconds) => remaining <= seconds)
  const urgent = remaining <= URGENT_SECONDS
  return (
    <>
      <span className="stat-label" id="remaining-time-label">
        남은 시간
      </span>
      <span
        className={urgent ? 'stat-value is-urgent' : 'stat-value'}
        role="timer"
        aria-labelledby="remaining-time-label"
      >
        {formatClock(remaining)}
      </span>
      {/* 눈으로 보는 덧말. 화면 읽기 프로그램에는 남은 시간(timer)과 아래 알림이 같은 것을 알려 주므로 숨긴다. */}
      {urgent ? (
        <span className="stat-note arena-time-urgent" aria-hidden="true">
          <IconAlert size={13} />1분 안
        </span>
      ) : (
        <span className="stat-note" aria-hidden="true">
          / {formatClock((endsAtMs - startsAtMs) / 1000)}
        </span>
      )}
      {/* 글자가 바뀔 때만 읽는다. 남은 시간이 기준을 지날 때만 문장이 바뀐다. */}
      <p className="visually-hidden" aria-live="polite">
        {milestone === undefined ? '' : `${milestone / 60}분 남았어요.`}
      </p>
    </>
  )
}

/**
 * 남은 시간 칸 아래의 가는 막대. 대결 시간 중 지난 시간의 비율이다. 장식이라 화면 읽기 프로그램에서 숨긴다.
 * 자기 시계를 따로 들고 있어서 매초 이 막대만 다시 그려진다.
 */
export function TimeProgress({ startsAtMs, endsAtMs, offsetMs }: RemainingTimeProps) {
  const now = useServerNow(offsetMs, startsAtMs)
  const duration = endsAtMs - startsAtMs
  const ratio = duration <= 0 ? 1 : Math.min(1, Math.max(0, (now - startsAtMs) / duration))
  const urgent = Math.ceil((endsAtMs - now) / 1000) <= URGENT_SECONDS
  return (
    <span className={urgent ? 'meter arena-time-meter is-urgent' : 'meter arena-time-meter'} aria-hidden="true">
      <span style={{ width: `${(ratio * 100).toFixed(2)}%` }} />
    </span>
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
      <>
        <span className="stat-label">내 점수</span>
        <span className="stat-value verdict-ac">{formatClock(participant.scoreSeconds)}</span>
        <span className="stat-note">맞혔어요</span>
      </>
    )
  }
  return <ScoreIfSolvedNow view={view} participant={participant} offsetMs={offsetMs} />
}

function ScoreIfSolvedNow({ view, participant, offsetMs }: ScoreStatProps) {
  const startsAtMs = view.startsAt === null ? 0 : Date.parse(view.startsAt)
  const now = useServerNow(offsetMs, startsAtMs)
  return (
    <>
      <span className="stat-label">내 점수</span>
      <span className="stat-value">{formatClock(scoreIfSolvedAt(view, participant, now))}</span>
      <span className="stat-note">지금 맞히면</span>
    </>
  )
}
