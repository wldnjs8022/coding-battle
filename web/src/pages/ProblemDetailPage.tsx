import Markdown from 'react-markdown'
import { Link, useParams } from 'react-router'
import remarkGfm from 'remark-gfm'
import type { ProblemDetail } from '../api/types.ts'
import { useApi } from '../api/useApi.ts'
import { ProblemLimits } from '../components/ProblemLimits.tsx'

export function ProblemDetailPage() {
  const { slug = '' } = useParams()
  const problem = useApi<ProblemDetail>(`/api/problems/${encodeURIComponent(slug)}`)

  if (problem.status === 'loading') {
    return (
      <p className="muted" role="status">
        불러오는 중…
      </p>
    )
  }

  if (problem.status === 'error') {
    if (problem.error.status === 404) {
      return (
        <div className="empty-state">
          <title>문제를 찾을 수 없어요 · 코테 대결</title>
          <h1>문제를 찾을 수 없어요</h1>
          <Link to="/problems">문제 목록으로 돌아가기</Link>
        </div>
      )
    }
    return (
      <p className="error-box" role="alert">
        {problem.error.detail}
      </p>
    )
  }

  const { title, timeLimitMs, memoryMb, statementMd } = problem.data
  return (
    <article>
      <title>{`${title} · 코테 대결`}</title>
      <Link to="/problems" className="back-link">
        <span aria-hidden="true">←</span> 문제 목록
      </Link>
      <h1>{title}</h1>
      <ProblemLimits timeLimitMs={timeLimitMs} memoryMb={memoryMb} />
      {/* 본문의 HTML 태그는 그리지 않고 글자로 보여 준다. (react-markdown 기본 동작) */}
      <div className="markdown">
        <Markdown remarkPlugins={[remarkGfm]}>{statementMd}</Markdown>
      </div>
    </article>
  )
}
