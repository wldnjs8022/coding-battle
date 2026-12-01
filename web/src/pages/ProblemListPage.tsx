import { Link } from 'react-router'
import type { ProblemSummary } from '../api/types.ts'
import { useApi } from '../api/useApi.ts'
import { ProblemLimits } from '../components/ProblemLimits.tsx'

export function ProblemListPage() {
  const problems = useApi<ProblemSummary[]>('/api/problems')

  return (
    <>
      <title>문제 목록 · 코테 대결</title>
      <h1>문제 목록</h1>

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

      {problems.status === 'success' && problems.data.length > 0 && (
        <ul className="problem-list">
          {problems.data.map((problem) => (
            <li key={problem.slug}>
              <Link to={`/problems/${encodeURIComponent(problem.slug)}`} className="problem-card">
                <span className="problem-title">{problem.title}</span>
                <ProblemLimits timeLimitMs={problem.timeLimitMs} memoryMb={problem.memoryMb} />
              </Link>
            </li>
          ))}
        </ul>
      )}
    </>
  )
}
