import { useEffect, useState } from 'react'

/** 초가 바뀌는 순간보다 이만큼 늦게 깨운다. 경계 바로 앞에서 깨어 같은 숫자를 한 번 더 그리지 않게 한다. */
const TICK_SLACK_MS = 20

/**
 * 지금 서버 시각(ms)의 어림값을 돌려주고, anchorMs(서버 시각)에서 1초씩 지날 때마다 다시 그리게 한다.
 * 서버 시각은 이 컴퓨터의 시각에 offsetMs(서버 시계와의 차이)를 더한 값이다.
 *
 * 남은 시간(끝나는 시각까지), 카운트다운(시작 시각까지), 지금 맞히면 받을 점수(시작 시각부터)는 모두 시작 시각과 같은
 * 박자로 1초씩 바뀐다(대결 시간과 카운트다운은 초 단위다). 그래서 anchorMs에 시작 시각을 주면 숫자가 바뀌는 그때에만
 * 다시 그린다. 이 훅은 그 숫자를 보여 주는 작은 컴포넌트에서만 쓴다. 방 화면 전체가 매초 다시 그려지면 문제 본문
 * 마크다운까지 매초 다시 그리게 된다.
 */
export function useServerNow(offsetMs: number, anchorMs: number): number {
  const [localNow, setLocalNow] = useState(() => Date.now())

  useEffect(() => {
    const serverNow = Date.now() + offsetMs
    const sinceTick = (((serverNow - anchorMs) % 1000) + 1000) % 1000
    const timer = window.setTimeout(() => setLocalNow(Date.now()), 1000 - sinceTick + TICK_SLACK_MS)
    return () => window.clearTimeout(timer)
  }, [localNow, offsetMs, anchorMs])

  return localNow + offsetMs
}

/**
 * 지금 서버 시각의 어림값(ms) = 이 컴퓨터 시각 + 시계 차이. 버튼을 눌렀을 때처럼 이벤트를 처리하는 중에만 부른다.
 * 렌더링 중에 부르면 그릴 때마다 값이 달라진다(매초 바뀌는 숫자는 useServerNow가 따로 그린다).
 */
export function readServerNow(offsetMs: number): number {
  return Date.now() + offsetMs
}
