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

/** 이 문제에 낸 내 제출 목록 (최근 20개, 새것부터) */
export function SubmissionHistory({ history, onSelect, notice, error }: SubmissionHistoryProps) {
  return (
    <section aria-labelledby="history-title">
      <h2 id="history-title" className="section-title">
        내 제출
      </h2>

      {history.status === 'loading' && (
        <p className="muted" role="status">
          불러오는 중…
        </p>
      )}

      {history.status === 'error' && (
        <p className="error-box" role="alert">
          {history.error.detail}
        </p>
      )}

      {history.status === 'success' && history.data.length === 0 && (
        <p className="muted">아직 이 문제에 제출한 코드가 없어요.</p>
      )}

      {history.status === 'success' && history.data.length > 0 && (
        <>
          <p className="field-hint" role="status">
            {notice ?? '누르면 그 제출의 코드를 편집기로 불러와요.'}
          </p>
          {error !== null && (
            <p className="error-box" role="alert">
              {error}
            </p>
          )}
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
                  {item.failedCase !== null && <span>{testCaseLabel(item.failedCase)}</span>}
                  {item.timeMs !== null && <span className="history-time-ms">{item.timeMs}ms</span>}
                </button>
              </li>
            ))}
          </ul>
        </>
      )}
    </section>
  )
}
