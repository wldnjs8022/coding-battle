import { useEffect, useRef, useState } from 'react'
import { type ApiError, toApiError } from '../api/client.ts'
import type { BattleView } from '../api/types.ts'
import { IconSparkle } from '../components/icons.tsx'
import { formatClock, formatDuration } from './battleText.ts'
import { myAiHint, myWrittenHints, openingHintEndsBattle } from './battleView.ts'
import { readServerNow, useServerNow } from './useServerNow.ts'

// 5단계의 AI 힌트. 글 힌트를 모두 연 뒤에 한 번, 편집기의 지금 코드를 보내 AI(Claude)에게 힌트를 받는다.
// 서버는 AI가 답할 때까지(보통 몇 초) 요청을 붙잡고 있다가, 답을 받아 적은 뒤에 응답한다. 그동안 기다리는 것은 이 요청
// 하나뿐이고 화면의 다른 일(남은 시간, 소식, 제출)은 그대로 된다.

/**
 * 서버가 "받는 중"이라고 알려 준 요청(새로고침하기 전에 보낸 것, 같은 닉네임의 다른 탭이 보낸 것)을 기다릴 때 뷰를 다시 받는
 * 간격. 답이 적히면 HINT_USED 소식이 와서 바로 다시 받지만, 실패하면 아무 소식이 없어서 물어봐야 안다.
 */
const PENDING_CHECK_INTERVAL_MS = 3000

/** 서버가 알려 준 요청이 답 없이 끝났을 때의 문장. 서버의 AI_HINT_FAILED와 같다. 그 요청은 아무것도 적지 않았다. */
const FAILED_WHILE_AWAY = 'AI 힌트를 받지 못했어요. 벌점은 매기지 않았어요. 다시 시도해 주세요.'

/**
 * 답이 왔을 때 포커스를 옮기지 않으면 알림 영역으로 읽어 주는 문장. 받은 힌트의 글은 "AI 힌트와 기록" 패널의 AI 힌트 칸에 있다.
 * 패널은 넓은 화면에서는 오른쪽, 좁은 화면에서는 편집기 아래에 있어서 자리(오른쪽 등)를 말하지 않고 패널 이름으로 말한다.
 */
const ARRIVAL_TEXT = 'AI 힌트를 받았어요. AI 힌트와 기록 패널에서 볼 수 있어요.'

/** ISO 시각을 ms로. 없거나 읽지 못하면 null */
function parseTime(time: string | null): number | null {
  const ms = time === null ? Number.NaN : Date.parse(time)
  return Number.isNaN(ms) ? null : ms
}

/**
 * 요청이 실패했을 때 보여 줄 문장. 서버가 거절했으면(4xx) 아무것도 적지 않았으니 벌점이 더해지지 않았다고 함께 알린다.
 * AI_HINT_FAILED(503)는 서버의 문장이 그것까지 말한다. 서버에 닿지 못했거나 응답을 읽지 못했으면 서버가 힌트를 적었는지
 * 알 수 없어서 벌점이 없다고 말하지 않는다. 다시 받은 뷰가 알려 준다(useBattleRoom의 requestAiHint).
 * 이미 받는 중인 요청이 있으면(AI_HINT_PENDING) 문장을 띄우지 않는다. 다시 받은 뷰가 그 요청을 기다리는 모습을 보여 준다.
 */
function failureText(error: ApiError): string | null {
  if (error.code === 'AI_HINT_PENDING') {
    return null
  }
  if (error.code === 'AI_HINT_FAILED') {
    return error.detail
  }
  const refused = error.status >= 400 && error.status < 500 && error.code !== 'UNKNOWN_ERROR'
  return refused
    ? `${error.detail} 이 요청으로는 벌점이 더해지지 않았어요.`
    : `${error.detail} 그사이 서버가 AI 힌트를 받아 적었다면 곧 힌트 칸에 나와요.`
}

interface AiHintPanelProps {
  view: BattleView
  offsetMs: number
  /** AI 힌트를 요청한다. 편집기의 지금 코드를 보낸다. AI가 답할 때까지 끝나지 않는다. */
  onRequest: () => Promise<void>
  /** 뷰를 서버에서 다시 받는다. */
  onRefresh: () => void
  /**
   * 이 화면을 연 뒤에 AI 힌트의 글이 왔다(새로고침했을 때 이미 있던 힌트에는 부르지 않는다).
   * focusLost가 true면(누르던 버튼이 사라져 포커스가 갈 곳을 잃었다) 부모는 패널을 열어 AI 칸을 펼치고 그 칸의 AI 힌트 상자로
   * 포커스를 옮긴다. false면(편집기 등 다른 곳에 포커스가 있다) 부모는 닫힌 패널을 그대로 두고, 열려 있으면 AI 칸만 펼친다
   * (포커스는 옮기지 않는다). 이때는 이 컴포넌트가 알림 영역으로 알린다. 받았다는 한 줄과 패널 AI 칸의 배지가 눈으로 알린다.
   */
  onAiHintArrived: (focusLost: boolean) => void
  /** "AI 힌트 보기": 패널을 열어 AI 칸을 펼치고 AI 힌트 상자로 포커스를 옮긴다. */
  onShowAiHint: () => void
  /**
   * 답을 기다리는 중인지가 바뀌면 부른다(처음 그린 뒤에도 한 번). 패널의 AI 칸이 "받는 중"이라고 적는 데 쓴다. 기다리는지는
   * 이 컴포넌트만 정한다(이 탭의 요청, 서버가 알려 준 요청, 실패 문장을 보여 주는 동안은 따르지 않음).
   */
  onWaitingChange: (waiting: boolean) => void
}

/**
 * 힌트 칸의 AI 힌트 부분. 글 힌트를 모두 열기 전에는 받을 수 있게 되는 때를, 그 뒤에는 "AI 힌트 받기" 버튼을 보여 준다.
 * 누르면 벌점과 보내는 것을 알리고 한 번 더 묻는다. 상대가 이미 맞혔으면 글 힌트처럼 받자마자 대결이 끝나고 질 수 있다고
 * 알린다. 답을 기다리는 동안 버튼을 막고 지난 초를 보여 준다. 새로고침해도 서버가 받는 중이라고 알려 주면(뷰의
 * aiHintRequestedAt) 그 요청을 이어서 기다린다.
 * 받은 힌트의 글은 "AI 힌트와 기록" 패널의 "AI 힌트" 칸(BattleArena)에 있고, 여기는 받았다는 한 줄과 "AI 힌트 보기" 버튼만 둔다.
 * 패널을 접어도 이 컴포넌트는 늘 문제 칸에 그려져 있어서 기다리는 상태, 알림 영역, 실패 문장이 사라지지 않는다.
 * AI 힌트가 꺼져 있으면(rules.aiHintEnabled가 false) 아무것도 그리지 않는다. 그전에 받은 AI 힌트의 줄만 보여 준다.
 */
export function AiHintPanel({
  view,
  offsetMs,
  onRequest,
  onRefresh,
  onAiHintArrived,
  onShowAiHint,
  onWaitingChange,
}: AiHintPanelProps) {
  // 이 탭이 보낸 요청이 답을 기다리는 중이면 보낸 때(서버 시각의 어림값, ms). 아니면 null
  const [sentAtMs, setSentAtMs] = useState<number | null>(null)
  // 이 탭이 보낸 요청의 실패
  const [error, setError] = useState<string | null>(null)
  // 마지막으로 따라 기다린, 서버가 알려 준 요청(받는 중 표시의 시각). 이 탭이 새로 요청하면 지운다.
  const [followedSinceMs, setFollowedSinceMs] = useState<number | null>(null)
  const arrivalRef = useRef<HTMLParagraphElement>(null)

  const { rules, me } = view
  const aiHint = myAiHint(view)
  const hasAiHint = aiHint !== null
  // 받았는지는 글이 왔는지보다 먼저 알 수 있다. 내 HINT_USED(3단계) 소식은 글 없이 오고, 글은 곧 다시 받는 뷰에 있다.
  const received = hasAiHint || me.aiHintUsed
  const unlocked = myWrittenHints(view).length >= rules.hintCount
  const canRequest = rules.aiHintEnabled && !received && !me.solved && unlocked
  const serverSinceMs = parseTime(view.aiHintRequestedAt)
  // 서버가 알려 준 요청은 이 탭이 보낸 요청이 없고 보여 줄 실패도 없을 때만 따른다. 이 탭의 요청이 실패한 직후에는
  // 그 전에 받은 뷰가 아직 받는 중이라고 할 수 있어서다(실패하면 뷰를 곧 다시 받아 바로잡는다).
  const followsServer = !received && !me.solved && sentAtMs === null && error === null && serverSinceMs !== null
  // 맞힌 뒤에는 기다리지 않는다. 그 요청의 답은 서버가 적지 않는다(ALREADY_SOLVED, 벌점 없음).
  const waitingSinceMs = received || me.solved ? null : (sentAtMs ?? (followsServer ? serverSinceMs : null))
  const waiting = waitingSinceMs !== null
  const penaltyText = formatDuration(rules.aiHintPenaltySeconds)

  // 따라 기다리는 서버의 요청을 기억해 둔다(그리는 중에 바꾸는 상태다. 바꾼 뒤에는 조건이 거짓이라 한 번만 바꾼다).
  if (followsServer && serverSinceMs !== followedSinceMs) {
    setFollowedSinceMs(serverSinceMs)
  }
  // 따라 기다리던 요청이 힌트 없이 끝났으면(맞히지도 않았다) 실패한 것이다. 받는 중 표시는 실패해야, 또는 시작하고 AI
  // 제한 시간 + 30초가 지나야 지워진다. 적혔다면 표시를 지우는 같은 트랜잭션이 힌트를 적으므로 다시 받은 뷰에 힌트가
  // 있고, 소식(HINT_USED)이 먼저 오면 aiHintUsed가 먼저 바뀐다.
  const failedWhileAway =
    followedSinceMs !== null && serverSinceMs === null && !received && !me.solved && sentAtMs === null
  const shownError = error ?? (failedWhileAway ? FAILED_WHILE_AWAY : null)

  // 서버가 알려 준 요청을 기다리는 동안 뷰를 다시 받는다(위의 PENDING_CHECK_INTERVAL_MS).
  useEffect(() => {
    if (!followsServer) {
      return
    }
    const timer = window.setInterval(onRefresh, PENDING_CHECK_INTERVAL_MS)
    return () => window.clearInterval(timer)
  }, [followsServer, onRefresh])

  // 기다리는 중인지를 부모(BattleArena)에 알린다. 바뀔 때만 돈다(매초 돌지 않는다). StrictMode가 처음에 두 번 돌려도 같은 값이다.
  useEffect(() => {
    onWaitingChange(waiting)
  }, [waiting, onWaitingChange])

  // 답이 오면 부모(BattleArena)에 알린다. 누르던 버튼이 사라져 포커스가 갈 곳을 잃었으면 부모가 패널을 열어 AI 칸의 새 힌트로
  // 포커스를 옮긴다. 다만 몇 초 기다리는 사이 편집기 같은 다른 곳으로 옮겨 갔으면 포커스는 그대로 두고(쓰던 코드에서 끌어내지
  // 않는다) 부모도 닫힌 패널을 열지 않는다(대결 중에는 패널을 접어 둔다. 열려 있으면 AI 칸만 펼친다). 그때만 알림 영역으로
  // 알린다(옮기면 새 힌트를 읽어 주므로 두 번 읽지 않게). 포커스가 어디 있는지는 그린 뒤의 DOM에서만 알 수 있어서 effect에서
  // 정하고, 알림 글은 React가 자식을 그리지 않는 빈 요소에 직접 넣는다.
  // 처음 그릴 때 이미 힌트가 있으면(새로고침) 아무것도 하지 않는다.
  const hadAiHint = useRef(hasAiHint)
  useEffect(() => {
    if (hasAiHint && !hadAiHint.current) {
      const active = document.activeElement
      const focusLost = active === null || active === document.body
      onAiHintArrived(focusLost)
      if (!focusLost && arrivalRef.current !== null) {
        arrivalRef.current.textContent = ARRIVAL_TEXT
      }
    }
    hadAiHint.current = hasAiHint
  }, [hasAiHint, onAiHintArrived])

  /**
   * serverNowMs(서버 시각의 어림값)에 받으면 대결이 바로 끝나고 지는 경우의 묻는 말. 그런 경우가 아니면 null.
   * 이 말이 보통 때의 묻는 말을 대신하므로, 무엇을 어디로 보내는지와 받지 못하면 벌점이 없다는 것도 여기에 적는다.
   */
  function endingQuestion(serverNowMs: number): string | null {
    const opponentScore = view.opponent?.scoreSeconds ?? null
    if (opponentScore === null || !openingHintEndsBattle(view, serverNowMs, rules.aiHintPenaltySeconds)) {
      return null
    }
    return (
      `상대가 이미 맞혔어요(점수 ${formatClock(opponentScore)}). AI 힌트를 받으면 벌점(+${penaltyText})이 더해져서 ` +
      '지금 맞혀도 상대보다 점수가 낮아질 수 없어요. 그래서 답이 오자마자 대결이 끝나고 져요. ' +
      '편집기의 지금 코드와 마지막 채점 결과를 AI(Claude)에게 보내요. 받지 못하면 벌점은 없어요. ' +
      '힌트 글은 결과 화면에서 볼 수 있어요. 그래도 받을까요?'
    )
  }

  /**
   * 보통 때의 묻는 말. 벌점, 무엇을 어디로 보내는지, 실패하면 벌점이 없다는 것을 알린다. 상대가 이미 맞혔으면, 서버는 답이 온
   * 때 힌트를 적고 그때 조기 종료를 확인하므로 기다리는 사이에 대결이 끝날 수 있다는 것도 알린다(battleView.ts의
   * openingHintEndsBattle).
   */
  function usualQuestion(): string {
    let question =
      `AI 힌트를 받으면 점수에 벌점(+${penaltyText})이 더해져요. 편집기의 지금 코드와 마지막 채점 결과를 ` +
      'AI(Claude)에게 보내고, 답은 보통 몇 초 뒤에 와요. 받지 못하면 벌점은 없어요.'
    const opponentScore = view.opponent?.solved ? view.opponent.scoreSeconds : null
    if (opponentScore !== null) {
      question +=
        ` 상대는 이미 맞혔어요(점수 ${formatClock(opponentScore)}). 벌점은 답이 온 때 더해져서, 기다리는 사이 ` +
        '지금 맞혀도 상대보다 점수가 낮아질 수 없게 되면 답이 오자마자 대결이 끝나고 져요.'
    }
    return `${question} 받을까요?`
  }

  async function request() {
    // 버튼은 포커스를 지키려고 aria-disabled로만 막아 둔다. 막힌 동안 누른 것은 여기서 무시한다.
    if (waiting || !canRequest) {
      return
    }
    const ending = endingQuestion(readServerNow(offsetMs))
    if (!window.confirm(ending ?? usualQuestion())) {
      return
    }
    // 묻는 창이 떠 있는 동안에도 시간은 흐른다. 그사이 받자마자 끝나는 때가 됐으면 그렇다고 한 번 더 묻는다.
    if (ending === null) {
      const lateEnding = endingQuestion(readServerNow(offsetMs))
      if (lateEnding !== null && !window.confirm(lateEnding)) {
        return
      }
    }
    setError(null)
    setFollowedSinceMs(null)
    setSentAtMs(readServerNow(offsetMs))
    try {
      await onRequest()
    } catch (caught) {
      setError(failureText(toApiError(caught)))
    } finally {
      setSentAtMs(null)
    }
  }

  if (!rules.aiHintEnabled && !received) {
    return null
  }
  return (
    <div className="ai-hint">
      {/* 받았으면 한 줄과 버튼만. 글은 오른쪽 패널의 AI 칸에 있다(HINT_USED 소식이 글보다 먼저 오면 그 칸이 불러오는 중이라고 한다). */}
      {received && (
        <div className="ai-hint-received">
          <span className="icon-tile tone-violet">
            <IconSparkle size={14} />
          </span>
          <p className="ai-hint-received-text">
            AI 힌트를 받았어요 · 벌점 +{formatDuration(aiHint?.penaltySeconds ?? rules.aiHintPenaltySeconds)}
          </p>
          <button type="button" className="button button-secondary button-small" onClick={onShowAiHint}>
            AI 힌트 보기
          </button>
        </div>
      )}
      {rules.aiHintEnabled && !received && !me.solved && !unlocked && (
        <p className="muted">글 힌트를 모두 열면 AI 힌트를 받을 수 있어요(벌점 +{penaltyText}).</p>
      )}
      {canRequest && (
        <button type="button" className="button button-secondary" onClick={request} aria-disabled={waiting}>
          AI 힌트 받기 (벌점 +{penaltyText})
        </button>
      )}
      <div className="ai-hint-status">
        {/* aria-live 영역은 처음부터 화면에 있어야 안의 글자가 바뀔 때 읽어 준다. 그래서 늘 그려 둔다.
            매초 바뀌는 지난 초는 이 영역 밖에 둔다. 안에 두면 매초 읽는다. */}
        <div role="status">{waiting && <p className="in-progress">AI 힌트를 받고 있어요.</p>}</div>
        {waitingSinceMs !== null && <WaitingTime sinceMs={waitingSinceMs} offsetMs={offsetMs} />}
      </div>
      {/* 답이 왔다는 알림. 위의 effect가 글을 넣는다. 자식을 그리지 않으므로 React가 이 글을 지우지 않는다. */}
      <p className="visually-hidden" role="status" ref={arrivalRef} />
      {waiting && <p className="field-hint">기다리는 동안에도 코드를 고치고 제출할 수 있어요. 남은 시간도 그대로 흘러요.</p>}
      {/* 맞힌 뒤에는 실패 문장을 띄우지 않는다. 다시 받을 수 없어서 "다시 시도해 주세요"가 맞지 않고, 받지 않은 AI 힌트에는
          벌점도 없다. 기다리는 사이 맞혀 AI가 실패했거나, 실패한 뒤 다시 누르지 않고 맞힌 때다. */}
      {shownError !== null && !received && !me.solved && (
        <p className="error-box" role="alert">
          {shownError}
        </p>
      )}
    </div>
  )
}

/**
 * AI 힌트를 기다린 시간 "12초 지났어요". 매초 바뀌므로 role="timer"로 둔다. 화면 읽기 프로그램은 바뀔 때마다 읽지 않고, 그
 * 자리에 가면 읽는다.
 */
function WaitingTime({ sinceMs, offsetMs }: { sinceMs: number; offsetMs: number }) {
  const now = useServerNow(offsetMs, sinceMs)
  const seconds = Math.max(0, Math.floor((now - sinceMs) / 1000))
  return (
    <span className="muted ai-hint-elapsed" role="timer">
      {seconds}초 지났어요
    </span>
  )
}
