import type { Ref } from 'react'
import { Link } from 'react-router'
import type { BattleHint, PracticeHint } from '../api/types.ts'
import { HintBox } from '../battle/HintBox.tsx'

/** 연습 힌트를 열다 난 에러 */
export interface PracticeHintError {
  /** 보여 줄 문장(ApiError의 detail). 대개 서버의 문장이고, 서버에 닿지 못했거나 응답을 읽지 못했으면 client.ts가 만든 문장이다. 화면에 그대로 보여 준다. */
  detail: string
  /** 끝나지 않은 대결에 참여 중이라 막혔으면(PRACTICE_HINTS_LOCKED) 그 대결의 id. 아니면 null */
  battleId: number | null
}

interface PracticeHintsProps {
  /** 이 문제의 글 힌트 수 */
  hintCount: number
  /** 연 힌트. 단계 순서 */
  hints: PracticeHint[]
  /** 다음 단계를 받는 중인지 */
  loading: boolean
  /** 마지막으로 열다 난 에러. 없으면 null */
  error: PracticeHintError | null
  onOpenNext: () => void
  /** 마지막으로 연 힌트 상자. 방금 연 힌트로 포커스를 옮길 때 쓴다(HintBox의 tabIndex={-1}). */
  lastHintRef: Ref<HTMLDivElement>
  /** "N단계 힌트 열기" 버튼. 받는 동안 포커스가 그대로 여기 있었는지 볼 때 쓴다. */
  openButtonRef: Ref<HTMLButtonElement>
}

/**
 * 연습 화면 오른쪽 패널의 "힌트" 칸 내용. 글 힌트를 벌점 없이 1단계부터 하나씩 연다(묻는 창도 없다).
 * 칸 머리(SideRail의 h2 버튼 "힌트")가 제목이므로 여기에는 제목을 따로 두지 않는다. 힌트 상자 안의 제목은 h3다(HintBox).
 *
 * 패널은 펼친 칸만 그리므로 이 컴포넌트는 칸을 펼칠 때 마운트되고 접으면 사라진다. 그래서 상태(연 힌트, 받는 중, 에러)를
 * 갖지 않고 모두 ProblemWorkspace에서 받는다. 에러 상자도 눈으로 보는 글일 뿐 알림 영역(role=alert)이 아니다(패널 칸 안에는
 * 알림 영역을 두지 않는다, SideRail). 읽어 주는 것은 ProblemWorkspace가 편집기 판의 아래 줄에 늘 그려 두는 숨은 알림 영역이
 * 한다(여기에도 role을 두면 칸이 펼쳐져 있을 때 두 번 읽는다).
 */
export function PracticeHints({
  hintCount,
  hints,
  loading,
  error,
  onOpenNext,
  lastHintRef,
  openButtonRef,
}: PracticeHintsProps) {
  const nextLevel = hints.length + 1
  return (
    <div className="practice-hints">
      <p className="muted">벌점 없이 1단계부터 하나씩 열어 볼 수 있어요. 대결에 참여하는 동안에는 열 수 없어요.</p>
      {hints.map((hint, index) => (
        <HintBox
          key={hint.level}
          hint={toHintBoxHint(hint)}
          showPenalty={false}
          ref={index === hints.length - 1 ? lastHintRef : undefined}
        />
      ))}
      {/* disabled 대신 aria-disabled로 막는다. 포커스가 있는 버튼이 disabled가 되면 포커스가 페이지 맨 앞으로 튄다.
          받는 중에 누른 것은 ProblemWorkspace의 openNextHint가 무시한다. */}
      {nextLevel <= hintCount && (
        <button
          ref={openButtonRef}
          type="button"
          className="button button-secondary"
          onClick={onOpenNext}
          aria-disabled={loading}
        >
          {nextLevel}단계 힌트 열기
        </button>
      )}
      {error !== null && (
        <p className="error-box">
          {error.detail}
          {/* 대결 탭을 닫았다면 이 링크가 그 대결로 돌아가는 길이다(대결 로비의 같은 링크처럼). */}
          {error.battleId !== null && (
            <>
              {' '}
              <Link to={`/battles/${error.battleId}`}>참여 중인 대결로 가기</Link>
            </>
          )}
        </p>
      )}
    </div>
  )
}

/**
 * HintBox는 대결의 힌트 모양(BattleHint)을 받는다. 연습 힌트에는 벌점이 없고(showPenalty={false}라 보이지도 않는다)
 * AI 힌트도 아니다. 대결 화면이 쓰는 HintBox는 그대로 두고 여기서 모양만 맞춘다.
 */
function toHintBoxHint(hint: PracticeHint): BattleHint {
  return { level: hint.level, text: hint.text, penaltySeconds: 0, ai: false }
}
