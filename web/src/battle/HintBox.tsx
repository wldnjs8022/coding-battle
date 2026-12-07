import type { Ref } from 'react'
import Markdown from 'react-markdown'
import remarkGfm from 'remark-gfm'
import type { BattleHint } from '../api/types.ts'
import { formatDuration } from './duration.ts'

interface HintBoxProps {
  hint: BattleHint
  /** 제목 옆에 이 힌트의 벌점을 보여 줄지. 결과 화면에서는 점수 표와 그 아래 설명이 대신한다. 연습 화면에는 벌점이 없다. */
  showPenalty: boolean
  /** 대결 화면과 연습 화면이 방금 연 힌트로 포커스를 옮길 때 쓴다(tabIndex={-1}). */
  ref?: Ref<HTMLDivElement>
}

/**
 * AI 힌트에서 그리지 않는 마크다운 요소. 그림은 그리면 브라우저가 그 주소로 요청을 보낸다. 코드 블록(pre)은 AI가 코드를 쓰지
 * 않기로 한 약속을 깬 것이다. 서버가 코드 블록을 지우고 보내지만(aihint.AiHintText) 화면에서도 한 번 더 막는다. 둘 다 안의
 * 글까지 통째로 뺀다. 변수 이름을 감싸는 인라인 코드는 그대로 둔다.
 */
const AI_HINT_DISALLOWED = ['img', 'pre']

/**
 * 내가 연 힌트 하나. 대결 화면의 힌트 칸과 결과 화면이 함께 쓰고, 연습 화면의 "힌트" 칸(submission/PracticeHints.tsx)도
 * 글 힌트를 이것으로 보여 준다. 글은 마크다운으로 보여 주고, 글 안의 HTML 태그는
 * 그리지 않고 글자로 보여 준다(react-markdown 기본 동작). AI 힌트는 제목과 띠 색으로 글 힌트와 가르고, 그때의 내 코드를 보고
 * AI가 쓴 글이라 틀릴 수도 있다고 적는다. 문제를 낸 사람이 쓴 글 힌트와 같은 무게로 읽지 않게 하려는 것이다. AI 힌트에서는
 * 그림과 코드 블록을 그리지 않는다(AI_HINT_DISALLOWED).
 */
export function HintBox({ hint, showPenalty, ref }: HintBoxProps) {
  return (
    <div className={hint.ai ? 'hint-box is-ai' : 'hint-box'} ref={ref} tabIndex={-1}>
      <h3 className="hint-title">
        {hint.ai ? 'AI 힌트' : `${hint.level}단계 힌트`}
        {showPenalty && <span className="muted"> (벌점 +{formatDuration(hint.penaltySeconds)})</span>}
      </h3>
      {hint.ai && <p className="hint-note">AI가 그때의 내 코드를 보고 쓴 힌트예요. 틀릴 수도 있어요.</p>}
      <div className="markdown hint-text">
        <Markdown remarkPlugins={[remarkGfm]} disallowedElements={hint.ai ? AI_HINT_DISALLOWED : undefined}>
          {hint.text}
        </Markdown>
      </div>
    </div>
  )
}
