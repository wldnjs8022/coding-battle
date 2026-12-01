import { Link } from 'react-router'

export function NotFoundPage() {
  return (
    <main className="center-page">
      <title>페이지를 찾을 수 없어요 · 코테 대결</title>
      <div className="card">
        <h1 className="card-title">페이지를 찾을 수 없어요</h1>
        <p className="muted">주소를 다시 확인해 주세요.</p>
        <Link to="/problems">문제 목록으로 가기</Link>
      </div>
    </main>
  )
}
