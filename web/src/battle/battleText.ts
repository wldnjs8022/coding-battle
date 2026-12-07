import type { BattleParticipant, BattleView } from '../api/types.ts'
import { VERDICT_LABELS } from '../submission/labels.ts'
import { secondsSinceStart, writtenHintsUsed } from './battleView.ts'

// 대결 화면에 보여 주는 글자와 시간 표시. 판정 이름은 연습 화면과 같은 것(submission/labels.ts)을 쓴다.

/** 초를 "05:07"처럼 분:초로. 분은 두 자리를 넘을 수 있다(틀린 벌점이 쌓인 점수 "125:30"). */
export function formatClock(totalSeconds: number): string {
  const seconds = Math.max(0, Math.floor(totalSeconds))
  const minutes = Math.floor(seconds / 60)
  return `${String(minutes).padStart(2, '0')}:${String(seconds % 60).padStart(2, '0')}`
}

/** 벌점 같은 길이를 "3분", "1분 30초", "45초"처럼. */
export function formatDuration(totalSeconds: number): string {
  const minutes = Math.floor(totalSeconds / 60)
  const seconds = totalSeconds % 60
  if (minutes === 0) {
    return `${seconds}초`
  }
  return seconds === 0 ? `${minutes}분` : `${minutes}분 ${seconds}초`
}

/** 벌점의 양 "+25:00", "+5:00"처럼 분:초로(분은 두 자리로 채우지 않는다). 현황 띠의 벌점 칸과 벌점 내역에 쓴다. */
export function formatPenalty(totalSeconds: number): string {
  const seconds = Math.max(0, Math.floor(totalSeconds))
  return `+${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`
}

/** 연 힌트 수 "2개" 또는 "3개(AI 힌트 포함)". 상대 요약과 결과 표에 쓴다. 벌점이 다른 AI 힌트가 들었는지 알 수 있게 한다. */
export function hintCountText(participant: BattleParticipant): string {
  return participant.aiHintUsed ? `${participant.hintsUsed}개(AI 힌트 포함)` : `${participant.hintsUsed}개`
}

/** "맞혔어요 · 점수 10:20" 또는 "아직 못 맞혔어요" */
export function solvedText(participant: BattleParticipant): string {
  if (participant.solved && participant.scoreSeconds !== null) {
    return `맞혔어요 · 점수 ${formatClock(participant.scoreSeconds)}`
  }
  return '아직 못 맞혔어요'
}

/** 결과 화면의 큰 제목. 이긴 사람은 서버가 정한다(winnerUserId). */
export function resultHeadline(view: BattleView): string {
  const winnerUserId = view.result?.winnerUserId ?? null
  if (winnerUserId === null) {
    return '비겼어요'
  }
  return winnerUserId === view.me.userId ? '이겼어요!' : '졌어요'
}

/** 화면에서 참가자를 부르는 말. 나는 "나", 상대는 "닉네임님" */
function nameOf(view: BattleView, participant: BattleParticipant | null): string {
  if (participant === null) {
    return '상대'
  }
  return participant.userId === view.me.userId ? '나' : `${participant.nickname}님`
}

/** 결과 화면에서 왜 끝났는지 한두 문장으로. */
export function finishReasonText(view: BattleView): string {
  const result = view.result
  if (result === null) {
    return ''
  }
  const winner = [view.me, view.opponent].find((participant) => participant?.userId === result.winnerUserId) ?? null
  const loser = winner === null ? null : winner.userId === view.me.userId ? view.opponent : view.me
  switch (result.finishReason) {
    case 'BOTH_SOLVED':
      return winner === null
        ? '둘 다 맞혔고 점수와 맞힌 시각까지 같아서 비겼어요.'
        : '둘 다 맞혀서 점수로 가렸어요. 점수가 같으면 먼저 맞힌 쪽이 이겨요.'
    // 점수는 낮을수록 이긴다. 못 맞힌 쪽이 지금 맞혀도 받을 점수가 맞힌 쪽의 점수 아래로 내려갈 수 없게 돼서 끝났다.
    // "상대"는 화면 어디서나 읽는 사람의 상대를 뜻하므로, 읽는 사람이 이겼는지 졌는지에 따라 문장을 나눈다.
    case 'OPPONENT_CANNOT_WIN':
      if (winner === null) {
        return '한 사람만 맞혔고, 다른 사람이 지금 맞혀도 그 점수보다 낮아질 수 없어서 일찍 끝났어요.'
      }
      return winner.userId === view.me.userId
        ? '나만 맞혔고, 상대가 지금 맞혀도 내 점수보다 낮아질 수 없어서 일찍 끝났어요.'
        : `${winner.nickname}님만 맞혔고, 내가 지금 맞혀도 그 점수보다 낮아질 수 없어서 일찍 끝났어요.`
    case 'TIME_UP':
      if (winner === null) {
        return view.me.solved
          ? '시간이 다 됐어요. 둘 다 맞혔고 점수와 맞힌 시각까지 같아서 비겼어요.'
          : '시간이 다 됐는데 둘 다 맞히지 못해서 비겼어요.'
      }
      return loser?.solved
        ? '시간이 다 됐어요. 둘 다 맞혀서 점수로 가렸어요.'
        : `시간이 다 됐어요. ${nameOf(view, winner)}만 맞혔어요.`
    case 'FORFEIT':
      if (loser === null) {
        return '한 사람이 기권했어요.'
      }
      return loser.userId === view.me.userId ? '내가 기권했어요.' : `${loser.nickname}님이 기권했어요.`
    case 'CANCELLED':
      return '시작하기 전에 방이 닫혔어요.'
  }
}

/**
 * 화면 읽기 프로그램에 알려 줄 내 소식. 이전 뷰와 새 뷰를 비교해 달라진 것만 문장으로 만든다(describeOpponentChanges와 같다).
 * - 채점이 끝난 내 제출의 판정. 채점 결과 상자(aria-live)는 제출 하나만 따라가므로(BattleResultBox), 상자가 보여 주는
 *   제출을 뺀 나머지의 판정을 여기서 알린다. 앞 제출의 채점을 기다리지 않고 다시 냈을 때 앞 제출의 판정, 새 제출을 보내는
 *   중이거나 보내기에 실패해 상자가 아무 제출도 보여 주지 않는 동안 나온 판정이 그렇다. 상자가 보여 주는 제출까지 알리면
 *   두 번 읽는다. 시간이 끝나 대결 화면이 사라진 뒤에는 결과 상자가 없으므로 모든 판정을 알린다.
 * - 맞힌 것과 점수. 앞에 낸 제출이 채점 중이면 나중에 낸 정답은 아직 맞힌 것으로 치지 않아서, 맞힌 때는 판정이 나온
 *   때와 다를 수 있다. 점수도 결과 상자에는 없다.
 *
 * @param boxShowsId 결과 상자가 지금 보여 주는 제출의 id. 상자가 없거나 아무 제출도 보여 주지 않으면 undefined
 */
export function describeMyChanges(previous: BattleView, next: BattleView, boxShowsId: number | undefined): string[] {
  if (previous.id !== next.id) {
    return []
  }
  const messages: string[] = []
  const beforeById = new Map(previous.mySubmissions.map((submission) => [submission.id, submission]))
  for (const submission of next.mySubmissions) {
    if (submission.id === boxShowsId || submission.status !== 'DONE' || submission.verdict === null) {
      continue
    }
    if (beforeById.get(submission.id)?.status !== 'DONE') {
      const elapsed = secondsSinceStart(next, submission.submittedAt)
      const when = elapsed === null ? '' : `(시작 후 ${formatClock(elapsed)})`
      messages.push(`내 제출${when}: ${VERDICT_LABELS[submission.verdict]}`)
    }
  }
  if (!previous.me.solved && next.me.solved && next.me.scoreSeconds !== null) {
    messages.push(`맞혔어요. 점수 ${formatClock(next.me.scoreSeconds)}`)
  }
  return messages
}

/**
 * 화면 읽기 프로그램에 알려 줄 상대의 소식. 이전 뷰와 새 뷰를 비교해 달라진 것만 문장으로 만든다.
 * 이벤트가 아니라 뷰를 비교하므로, 같은 소식이 두 번 오거나 다시 받은 뷰에 이미 들어 있어도 한 번만 알린다.
 * 내 소식은 describeMyChanges가, 대결 시작과 끝은 단계가 바뀔 때 방 화면이 알린다.
 */
export function describeOpponentChanges(previous: BattleView, next: BattleView): string[] {
  const opponent = next.opponent
  if (opponent === null || previous.id !== next.id) {
    return []
  }
  const name = `${opponent.nickname}님`
  // 다시 연결한 뒤 받은 뷰에서는 상대가 들어온 것과 준비한 것이 한꺼번에 보일 수 있어서, 들어온 것만 알리고 끝내지 않는다.
  const before = previous.opponent
  const messages: string[] = []
  if (before === null) {
    messages.push(`${name}이 들어왔어요.`)
  }
  if (!(before?.ready ?? false) && opponent.ready && next.status === 'WAITING') {
    messages.push(`${name}이 준비했어요.`)
  }
  const beforeById = new Map(previous.opponentSubmissions.map((submission) => [submission.id, submission]))
  for (const submission of next.opponentSubmissions) {
    const old = beforeById.get(submission.id)
    if (submission.status === 'DONE' && submission.verdict !== null) {
      if (old?.status !== 'DONE') {
        messages.push(`${name}의 제출: ${VERDICT_LABELS[submission.verdict]}`)
      }
    } else if (old === undefined) {
      messages.push(`${name}이 코드를 제출했어요.`)
    }
  }
  // 연 힌트 수에는 AI 힌트도 들어 있으므로 글 힌트와 AI 힌트를 따로 견준다. 다시 받은 뷰에서는 둘이 한꺼번에 보일 수 있다.
  const writtenAfter = writtenHintsUsed(opponent)
  if (writtenAfter > (before === null ? 0 : writtenHintsUsed(before))) {
    messages.push(`${name}이 힌트 ${writtenAfter}단계를 열었어요.`)
  }
  if (opponent.aiHintUsed && !(before?.aiHintUsed ?? false)) {
    messages.push(`${name}이 AI 힌트를 받았어요.`)
  }
  return messages
}
