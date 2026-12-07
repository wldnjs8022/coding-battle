import { useEffect, useRef, useState } from 'react'
import { Link } from 'react-router'
import { activeBattleIdOf } from '../api/battles.ts'
import type { ApiError } from '../api/client.ts'
import type { Verdict } from '../api/types.ts'
import { STATUS_LABELS, testCaseLabel, VERDICT_LABELS, verdictClassName, WORKER_HINT_DELAY_MS } from './labels.ts'
import type { JudgeState } from './useJudge.ts'

interface ResultPanelProps {
  state: JudgeState
  /** 결과를 물어보다 실패한 제출(id)을 다시 물어본다. */
  onRetry: (id: number) => void
}

/**
 * 채점 결과 상자. 상태가 바뀔 때마다 화면 읽기 프로그램이 새 내용을 읽어 준다.
 * 문제 화면에서는 편집기 판의 아래 줄(제출 버튼 왼쪽)에 놓인다. 상자 내용이 무엇인지 스스로 말하므로 "채점 결과" 제목은
 * 눈에서만 숨기고, 영역 이름과 제목 이동용으로 남겨 둔다.
 */
export function ResultPanel({ state, onRetry }: ResultPanelProps) {
  const done = state.phase === 'done' ? state.submission : null
  const boxRef = useRef<HTMLDivElement>(null)

  // "결과 다시 확인" 버튼은 누르면 사라진다. 키보드 포커스가 페이지 맨 앞(body)으로 튀지 않게 결과 상자로 옮긴다.
  function retry(id: number) {
    onRetry(id)
    boxRef.current?.focus()
  }

  // 판정에 따라 상자 왼쪽 띠와 글자의 색을 바꾼다.
  let boxClass = 'result-box'
  if (done !== null && done.verdict !== null) {
    boxClass += ` ${verdictClassName(done.verdict)}`
  } else if (state.phase === 'failed') {
    boxClass += ' verdict-fail'
  }

  return (
    <section className="result-panel" aria-labelledby="result-title">
      <h2 id="result-title" className="visually-hidden">
        채점 결과
      </h2>
      {/* aria-live 영역은 처음부터 화면에 있어야 안의 글자가 바뀔 때 읽어 준다. 그래서 늘 그려 둔다. */}
      <div ref={boxRef} className={boxClass} role="status" aria-live="polite" tabIndex={-1}>
        {state.phase === 'idle' && <p className="muted">제출하면 여기에 채점 결과가 나와요.</p>}
        {state.phase === 'submitting' && <p className="in-progress">제출하는 중…</p>}
        {state.phase === 'waiting' && <p className="in-progress">{STATUS_LABELS[state.status]}…</p>}
        {/* PENDING이 아니게 되면(채점 시작, 결과, 에러) WorkerHint가 사라지면서 안내도 타이머도 함께 사라진다.
            key를 제출 id로 주어 타이머가 그 제출 하나에만 속하게 한다. 다른 제출이면 새로 마운트되어 처음부터 잰다. */}
        {state.phase === 'waiting' && state.status === 'PENDING' && <WorkerHint key={state.id} />}
        {done !== null && <VerdictSummary result={done} />}
        {state.phase === 'failed' && <FailedSummary error={state.error} id={state.id} onRetry={retry} />}
      </div>
      {/* 컴파일 에러처럼 길 수 있는 설명은 소리 내어 다 읽지 않도록 aria-live 영역 밖에 둔다. */}
      {done !== null && <ResultMessage verdict={done.verdict} message={done.message} />}
    </section>
  )
}

/**
 * 판정에 붙은 설명(컴파일 에러 내용, 예외 요약 등). 없으면 아무것도 그리지 않는다. 대결 화면의 결과 상자도 쓴다.
 * javac의 출력은 여러 줄이고 ^로 자리를 가리키므로 줄을 바꾸지 않는다(넘치면 상자 안에서 가로로 스크롤).
 * 나머지는 상자 폭에 맞춰 줄을 바꾼다. 한 줄짜리 CE 안내(package 선언, Main 클래스, 컴파일 시간 초과)와 예외 한 줄
 * 등이다. 줄을 바꾸지 않으면 좁은 화면에서 안내 문장의 끝이 가려진다.
 */
export function ResultMessage({ verdict, message }: { verdict: Verdict | null; message: string | null }) {
  if (message === null) {
    return null
  }
  // javac가 낸 컴파일 에러 출력은 여러 줄이다. 채점기가 직접 쓰는 CE 안내는 한 줄이다.
  const compilerOutput = verdict === 'CE' && message.includes('\n')
  return <pre className={compilerOutput ? 'result-message' : 'result-message result-message-wrap'}>{message}</pre>
}

/**
 * 채점 대기가 길어질 때 보여 주는 안내 문장. 연습 화면의 WorkerHint와 대결 화면의 결과 상자가 함께 쓴다.
 * aria-live 영역 안에 두므로 나타날 때 한 번 읽힌다. 문장이 바뀌지 않아야 다시 읽히지 않는다.
 */
export function WorkerHintMessage() {
  return (
    <p className="result-hint">
      채점 워커(judge-worker)가 켜져 있는지 확인해 주세요. 워커를 켜면 다시 제출하지 않아도 여기에 결과가 나와요.
    </p>
  )
}

/**
 * 채점 대기가 길어지면 보여 주는 안내. 2단계부터는 judge-worker가 큐에서 요청을 꺼내 채점하므로, 워커를 켜지 않으면
 * 제출이 PENDING에 머문다. 에러가 아니라 큐에서 기다리는 것이라 흐린 글자로 차분하게 보여 준다. 앞에 다른 제출이
 * 밀려 있어도 늦어질 수 있으므로 "워커가 꺼져 있다"고 단정하지 않고 확인해 보라고만 한다.
 *
 * - 10초는 이 컴포넌트가 처음 그려진 때(이 화면이 이 제출을 기다리기 시작한 때)부터 타이머로 잰다.
 *   제출 시각(submittedAt)으로 재지 않는다. 그 값은 서버의 시계로 찍은 것이라 이 컴퓨터의 시계(Date.now())와 빼면
 *   두 시계가 어긋난 만큼 틀린다.
 * - 결과 상자는 aria-live 영역이라 안의 내용이 바뀌면 화면 읽기 프로그램이 읽는다. 안내 문장은 한 번 나타난 뒤로 바뀌지
 *   않으므로 한 번만 읽힌다. 폴링할 때마다 결과 상자를 다시 그려도 글자가 같으면 React가 DOM을 건드리지 않기 때문이다.
 *   "12초째 기다리는 중"처럼 매초 바뀌는 글자를 넣으면 그때마다 다시 읽힌다.
 */
function WorkerHint() {
  const [visible, setVisible] = useState(false)

  useEffect(() => {
    const timer = window.setTimeout(() => setVisible(true), WORKER_HINT_DELAY_MS)
    return () => window.clearTimeout(timer)
  }, [])

  if (!visible) {
    return null
  }
  return <WorkerHintMessage />
}

/** VerdictSummary가 보여 주는 값. 연습 제출(Submission)과 대결 제출(BattleSubmission)이 모두 이 모양을 갖는다. */
interface JudgedResult {
  verdict: Verdict | null
  failedCase: string | null
  timeMs: number | null
}

/** "7번 테스트에서 틀렸습니다" + "실행 시간 123ms". 대결 화면의 결과 상자도 쓴다. */
export function VerdictSummary({ result }: { result: JudgedResult }) {
  const { verdict, failedCase, timeMs } = result
  return (
    <>
      <p className="verdict-line">
        {failedCase !== null && `${testCaseLabel(failedCase)}에서 `}
        <strong>{verdict !== null ? VERDICT_LABELS[verdict] : STATUS_LABELS.DONE}</strong>
      </p>
      {timeMs !== null && <p className="muted">실행 시간 {timeMs}ms</p>}
    </>
  )
}

interface FailedSummaryProps {
  error: ApiError
  /** 결과를 물어보다 실패했으면 그 제출의 id. 제출 자체가 실패했으면 null */
  id: number | null
  onRetry: (id: number) => void
}

/**
 * 제출하거나 결과를 물어보다 난 에러. 에러의 문장(detail)을 맨 앞에 둔다. 대개 서버의 문장이고, 서버에 닿지 못했거나 응답을
 * 읽지 못했으면 client.ts가 만든 문장이다.
 * 끝나지 않은 대결에 참여 중이라 제출이 막혔으면(PRACTICE_SUBMISSIONS_LOCKED) 문장 아래에 "참여 중인 대결로 가기"를 둔다. 그
 * 대결이 끝나야 다시 낼 수 있고, 대결 탭을 닫았다면 이 링크가 그 대결로 돌아가는 길이다(대결 로비와 힌트 칸의 같은 링크처럼).
 * 결과를 물어보는 요청은 잠기지 않으므로 이 링크와 "결과 다시 확인"이 함께 나오지는 않는다. 결과 상자는 패널 밖에 늘 그려 두는
 * 알림 영역이라 링크의 글자도 문장에 이어 읽힌다.
 */
function FailedSummary({ error, id, onRetry }: FailedSummaryProps) {
  const battleId = activeBattleIdOf(error)
  return (
    <>
      <p>{error.detail}</p>
      {/* 문단으로 감싸 문장 아래 자기 줄에 둔다(styles/practice.css의 .result-battle-link). */}
      {battleId !== null && (
        <p className="result-battle-link">
          <Link to={`/battles/${battleId}`}>참여 중인 대결로 가기</Link>
        </p>
      )}
      {/* 제출은 됐는데 결과를 물어보다 실패했으면 다시 물어볼 수 있다. 제출이 실패했으면 다시 제출하면 된다(대결 때문에
          막혔으면 그 대결이 끝난 뒤에). */}
      {id !== null && (
        <button
          type="button"
          className="button button-secondary button-small retry-button"
          onClick={() => onRetry(id)}
        >
          결과 다시 확인
        </button>
      )}
    </>
  )
}
