import { Link } from 'react-router'
import { IconLogo } from '../components/icons.tsx'

/** 없는 주소. 로그인하지 않아도 보이고, 레일과 헤더가 있는 틀(Layout) 밖에 있다(자기 <main>을 그린다). */
export function NotFoundPage() {
  return (
    <main className="center-page">
      <title>페이지를 찾을 수 없어요 · 코테 대결</title>
      <div className="card center-card">
        <div className="center-card-brand">
          <span className="logo-tile">
            <IconLogo strokeWidth={2.2} />
          </span>
          <h1 className="card-title">페이지를 찾을 수 없어요</h1>
        </div>
        <p className="muted center-card-lead">주소를 다시 확인해 주세요.</p>
        <Link to="/problems" className="button button-primary center-card-action">
          문제 목록으로 가기
        </Link>
      </div>
    </main>
  )
}
