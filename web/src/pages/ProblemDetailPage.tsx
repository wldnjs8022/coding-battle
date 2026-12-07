import Markdown from 'react-markdown'
import { Link, useParams } from 'react-router'
import remarkGfm from 'remark-gfm'
import type { ProblemDetail } from '../api/types.ts'
import { useApi } from '../api/useApi.ts'
import { IconChevronLeft } from '../components/icons.tsx'
import { ProblemLimits } from '../components/ProblemLimits.tsx'
import { ProblemWorkspace } from '../submission/ProblemWorkspace.tsx'

export function ProblemDetailPage() {
  const { slug = '' } = useParams()
  const problem = useApi<ProblemDetail>(`/api/problems/${encodeURIComponent(slug)}`)

  if (problem.status === 'loading') {
    return (
      <div className="page">
        <p className="muted" role="status">
          불러오는 중…
        </p>
      </div>
    )
  }

  if (problem.status === 'error') {
    if (problem.error.status === 404) {
      return (
        <div className="page">
          <div className="empty-state">
            <title>문제를 찾을 수 없어요 · 코테 대결</title>
            <h1>문제를 찾을 수 없어요</h1>
            <Link to="/problems" className="button button-secondary">
              문제 목록으로 돌아가기
            </Link>
          </div>
        </div>
      )
    }
    return (
      <div className="page">
        <p className="error-box" role="alert">
          {problem.error.detail}
        </p>
      </div>
    )
  }

  const { title, timeLimitMs, memoryMb, statementMd, hintCount } = problem.data
  // 한 줄에 문제 판 | 편집기 판 | 오른쪽 패널(글 힌트, 내 제출). 넓고 높은 화면에서는 화면 높이를 채우고 판마다 안에서 스크롤한다.
  // 좁은 화면에서는 위아래로 쌓여 문서처럼 흐른다(styles/practice.css의 .practice-page).
  return (
    <div className="app-page practice-page">
      <article className="pane practice-problem">
        <title>{`${title} · 코테 대결`}</title>
        <div className="pane-body">
          <Link to="/problems" className="back-link">
            <IconChevronLeft size={14} />
            문제 목록
          </Link>
          <h1>{title}</h1>
          <ProblemLimits timeLimitMs={timeLimitMs} memoryMb={memoryMb} />
          {/* 본문의 HTML 태그는 그리지 않고 글자로 보여 준다. (react-markdown 기본 동작) */}
          <div className="markdown">
            <Markdown remarkPlugins={[remarkGfm]}>{statementMd}</Markdown>
          </div>
        </div>
      </article>
      {/* key가 바뀌면 React가 새로 마운트한다. 문제가 바뀌면 편집기, 초안, 채점 상태, 연 힌트를 모두 새로 시작하고,
          이전 문제의 결과 확인(폴링)은 언마운트되면서 멈춘다. ProblemWorkspace는 편집기 판과 오른쪽 패널을 함께 돌려주므로
          둘 다 이 grid의 칸이 된다. key는 slug뿐이라 hintCount가 바뀌어도 다시 마운트하지 않는다.
          문제를 받은 뒤에만 그리므로 여기서는 늘 수가 있다(ProblemWorkspace는 모를 때의 null도 받는다). */}
      <ProblemWorkspace key={slug} slug={slug} hintCount={hintCount} />
    </div>
  )
}
