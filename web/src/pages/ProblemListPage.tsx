import { Link } from 'react-router'
import type { ProblemSummary } from '../api/types.ts'
import { useApi } from '../api/useApi.ts'
import { IconChevronRight } from '../components/icons.tsx'
import { ProblemLimits } from '../components/ProblemLimits.tsx'

export function ProblemListPage() {
  const problems = useApi<ProblemSummary[]>('/api/problems')

  return (
    <div className="page">
      <title>문제 목록 · 코테 대결</title>
      <h1>문제 목록</h1>
      <p className="muted page-lead">문제를 골라 Java로 풀어 보세요. 대결에서도 이 문제들이 나와요.</p>

      {problems.status === 'loading' && (
        <p className="muted" role="status">
          불러오는 중…
        </p>
      )}

      {problems.status === 'error' && (
        <p className="error-box" role="alert">
          {problems.error.detail}
        </p>
      )}

      {problems.status === 'success' && problems.data.length === 0 && (
        <p className="muted">아직 문제가 없어요. problems/ 폴더에 문제를 넣고 api 서버를 다시 시작해 주세요.</p>
      )}

      {/* 카드 하나에 머리 줄과 문제 줄들. 줄마다 링크 하나(제목 + 제한 칩)라서 목록(ul)으로 둔다.
          머리 줄은 눈으로 보는 칸 이름이다. 링크 이름이 "시간 제한 2초 메모리 제한 256MB"까지 담고 있으므로
          화면 읽기 프로그램에서는 숨긴다. 좁은 화면에서는 머리 줄 대신 칩에 이름을 보여 준다(styles/practice.css). */}
      {problems.status === 'success' && problems.data.length > 0 && (
        <div className="card problem-table">
          <div className="problem-table-head" aria-hidden="true">
            <span>문제</span>
            <span>시간 제한</span>
            <span>메모리</span>
          </div>
          <ul className="problem-list">
            {problems.data.map((problem) => (
              <li key={problem.slug}>
                <Link to={`/problems/${encodeURIComponent(problem.slug)}`} className="problem-row">
                  {/* 띄어쓰기: 링크 이름이 "동전 최소 개수 시간 제한 2초 …"로 띄어 읽히게(grid라 화면에는 영향이 없다) */}
                  <span className="problem-title">{problem.title}</span>{' '}
                  <ProblemLimits timeLimitMs={problem.timeLimitMs} memoryMb={problem.memoryMb} />
                  <IconChevronRight className="problem-row-arrow" />
                </Link>
              </li>
            ))}
          </ul>
        </div>
      )}
    </div>
  )
}
