import type { SubmissionSummary } from '../api/types.ts'
import type { ApiState } from '../api/useApi.ts'
import { formatDateTime, STATUS_LABELS, testCaseLabel, VERDICT_LABELS, verdictClassName } from './labels.ts'

interface SubmissionHistoryProps {
  history: ApiState<SubmissionSummary[]>
  /** 항목을 누르면 그 제출의 id로 부른다. */
  onSelect: (id: number) => void
  /** 코드를 불러온 뒤 보여 줄 안내. 없으면 null */
  notice: string | null
  /** 코드를 불러오다 난 에러. 없으면 null */
  error: string | null
}

/**
 * 이 문제에 낸 내 제출 목록 (최근 20개, 새것부터). 문제 화면 오른쪽 패널의 "내 제출" 칸 내용이다.
 * 칸 머리(SideRail의 h2 버튼 "내 제출")가 제목이므로 여기에는 제목을 따로 두지 않는다.
 *
 * 패널은 펼친 칸만 그리므로 이 목록은 칸을 펼칠 때 마운트되고 접으면 사라진다. 그래서 목록 위의 안내 줄("…에 제출한 코드를
 * 불러왔어요.")과 불러오기 에러는 눈으로 보는 글일 뿐 알림 영역(role=status, role=alert)이 아니다. 읽어 주는 것은
 * ProblemWorkspace가 편집기 판에 늘 그려 두는 숨은 알림 영역이 한다(불러오는 사이 패널을 닫아도 읽어 준다. 여기에도
 * role을 두면 칸이 펼쳐져 있을 때 두 번 읽는다).
 * 목록을 불러오는 중, 불러오지 못함도 알림 영역이 아니다(패널 칸 안에는 알림 영역을 두지 않는다, SideRail). 칸을 펼칠 때
 * 글과 함께 그려지는 상태 글이고, 칸 머리 버튼 이름에도 같은 말("불러오는 중", "불러오지 못했어요")이 붙는다.
 */
export function SubmissionHistory({ history, onSelect, notice, error }: SubmissionHistoryProps) {
  return (
    <div className="practice-history">
      {history.status === 'loading' && <p className="muted">불러오는 중…</p>}

      {history.status === 'error' && <p className="error-box">{history.error.detail}</p>}

      {history.status === 'success' && history.data.length === 0 && (
        <p className="muted">아직 이 문제에 제출한 코드가 없어요.</p>
      )}

      {history.status === 'success' && history.data.length > 0 && (
        <>
          <p className="field-hint">{notice ?? '누르면 그 제출의 코드를 편집기로 불러와요.'}</p>
          {error !== null && <p className="error-box">{error}</p>}
          {/* 줄마다 진짜 버튼이라 Tab과 Enter/Space로 고를 수 있다. 버튼 이름은 줄의 글자 전체다
              (제출 시각, 판정, 틀린 테스트, 실행 시간). 보이는 자리는 CSS가 두 줄로 나눈다. */}
          <ul className="history-list">
            {history.data.map((item) => (
              <li key={item.id}>
                <button type="button" className="history-item" onClick={() => onSelect(item.id)}>
                  <time className="history-time" dateTime={item.submittedAt}>
                    {formatDateTime(item.submittedAt)}
                  </time>
                  {item.verdict !== null ? (
                    <span className={`history-result ${verdictClassName(item.verdict)}`}>
                      {VERDICT_LABELS[item.verdict]}
                    </span>
                  ) : (
                    <span className="history-result muted">{STATUS_LABELS[item.status]}</span>
                  )}
                  {item.failedCase !== null && <span className="history-case">{testCaseLabel(item.failedCase)}</span>}
                  {item.timeMs !== null && <span className="history-time-ms">{item.timeMs}ms</span>}
                </button>
              </li>
            ))}
          </ul>
        </>
      )}
    </div>
  )
}
