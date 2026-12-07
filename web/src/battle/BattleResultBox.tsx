import { useEffect, useState } from 'react'
import { getSubmission, type ApiError } from '../api/client.ts'
import type { BattleView } from '../api/types.ts'
import { STATUS_LABELS, verdictClassName, WORKER_HINT_DELAY_MS } from '../submission/labels.ts'
import { ResultMessage, VerdictSummary, WorkerHintMessage } from '../submission/ResultPanel.tsx'

/**
 * 채점 설명(컴파일 에러 내용 등)이 없는 채 채점이 끝난 것으로 보이면 이만큼 기다렸다가 따로 받아 온다.
 * 설명은 SUBMISSION_RESULT 소식에 실려 오는데, 판정은 다른 소식(OPPONENT_SUBMITTED)으로 먼저 알 수도 있다. 그때 바로
 * 받으러 가면 곧 올 설명을 괜히 한 번 더 받는다. 새로고침한 뒤처럼 그 소식이 다시 오지 않을 때만 받으려는 것이다.
 */
const MESSAGE_WAIT_MS = 1000

/** 제출 버튼을 누른 뒤의 상태. sent는 서버가 받았다는 뜻이고 결과는 소식으로 온다. */
export type BattleSubmitState =
  | { phase: 'idle' }
  | { phase: 'submitting' }
  | { phase: 'sent'; id: number }
  | { phase: 'failed'; error: ApiError }

interface BattleResultBoxProps {
  view: BattleView
  submit: BattleSubmitState
  messages: Readonly<Record<number, string | null>>
  loadMessage: (submissionId: number, signal: AbortSignal) => Promise<void>
}

/**
 * 내 마지막 제출의 채점 결과. 연습 화면의 결과 상자(ResultPanel)와 모양과 글자가 같다.
 * 방금 낸 제출이 있으면 그것을, 없으면(새로고침 등) 내 제출 중 가장 최근 것을 보여 준다.
 * 상자는 aria-live 영역이라 "제출하는 중…" → "채점 대기 중…" → "맞았습니다"처럼 바뀔 때마다 읽힌다.
 * 상자에 나오지 않는 제출의 판정과, 맞혔다는 것(점수와 함께)은 방 화면의 알림이 읽는다(battleText.ts의 describeMyChanges).
 * 그러려고 방 상태(battleRoomState.ts의 resultBox)도 아래와 같은 규칙으로 상자가 보여 주는 제출을 따라간다. 규칙을 바꾸면
 * 둘을 함께 바꾼다. 그래서 이 상자는 대결 중에 늘 보이는 곳(편집기 판의 아래 줄, 제출 버튼 옆)에 둔다.
 * 아래 줄이 좁아서 "채점 결과" 제목은 화면 읽기 프로그램에만 남긴다(영역 이름).
 */
export function BattleResultBox({ view, submit, messages, loadMessage }: BattleResultBoxProps) {
  let shownId: number | null = null
  if (submit.phase === 'sent') {
    shownId = submit.id
  } else if (submit.phase === 'idle') {
    shownId = view.mySubmissions.at(-1)?.id ?? null
  }
  const submission = shownId === null ? undefined : view.mySubmissions.find((item) => item.id === shownId)
  const done = submission?.status === 'DONE' ? submission : null
  // 서버는 받자마자 PENDING으로 답하므로, 소식이 오기 전(목록에 아직 없다)에도 채점 대기 중으로 보여 준다.
  const waitingStatus = shownId !== null && done === null ? (submission?.status ?? 'PENDING') : null

  const missingMessageId = done !== null && !Object.hasOwn(messages, done.id) ? done.id : null
  useEffect(() => {
    if (missingMessageId === null) {
      return
    }
    const controller = new AbortController()
    const timer = window.setTimeout(() => void loadMessage(missingMessageId, controller.signal), MESSAGE_WAIT_MS)
    return () => {
      window.clearTimeout(timer)
      controller.abort()
    }
  }, [missingMessageId, loadMessage])

  let boxClass = 'result-box'
  if (done !== null && done.verdict !== null) {
    boxClass += ` ${verdictClassName(done.verdict)}`
  } else if (submit.phase === 'failed') {
    boxClass += ' verdict-fail'
  }

  return (
    <section className="arena-result" aria-labelledby="battle-result-title">
      <h2 id="battle-result-title" className="visually-hidden">
        채점 결과
      </h2>
      {/* aria-live 영역은 처음부터 화면에 있어야 안의 글자가 바뀔 때 읽어 준다. 그래서 늘 그려 둔다. */}
      <div className={boxClass} role="status" aria-live="polite">
        {submit.phase === 'submitting' && <p className="in-progress">제출하는 중…</p>}
        {submit.phase === 'failed' && <p>{submit.error.detail}</p>}
        {waitingStatus !== null && <p className="in-progress">{STATUS_LABELS[waitingStatus]}…</p>}
        {/* key를 제출 id로 주어 타이머가 그 제출 하나에만 속하게 한다. 결과가 나오면 사라진다. */}
        {waitingStatus !== null && shownId !== null && <BattleWorkerHint key={shownId} submissionId={shownId} />}
        {done !== null && <VerdictSummary result={done} />}
        {submit.phase === 'idle' && shownId === null && <p className="muted">제출하면 여기에 채점 결과가 나와요.</p>}
      </div>
      {/* 컴파일 에러처럼 길 수 있는 설명은 소리 내어 다 읽지 않도록 aria-live 영역 밖에 둔다. */}
      {done !== null && <ResultMessage verdict={done.verdict} message={messages[done.id] ?? null} />}
    </section>
  )
}

/**
 * 채점 대기가 길어지면 채점 워커를 확인해 보라는 안내(연습 화면의 WorkerHint와 같은 문장).
 * 대결의 소식은 제출을 저장했을 때(PENDING)와 채점이 끝났을 때(DONE)만 온다. 그래서 화면의 상태만 보면 워커가 채점하고
 * 있는 중(JUDGING)인지 알 수 없다. 10초가 지나면 그 제출의 상태를 한 번 물어보고, 그때도 PENDING이면 안내를 띄운다.
 */
function BattleWorkerHint({ submissionId }: { submissionId: number }) {
  const [visible, setVisible] = useState(false)

  useEffect(() => {
    const controller = new AbortController()

    async function check() {
      try {
        const submission = await getSubmission(submissionId, controller.signal)
        if (submission.status === 'PENDING') {
          setVisible(true)
        }
      } catch {
        // 상태를 확인하지 못했으면 안내를 띄우지 않는다. 확인하지 못한 것을 워커 탓으로 돌리지 않으려는 것이다.
      }
    }

    const timer = window.setTimeout(() => void check(), WORKER_HINT_DELAY_MS)
    return () => {
      window.clearTimeout(timer)
      controller.abort()
    }
  }, [submissionId])

  return visible ? <WorkerHintMessage /> : null
}
