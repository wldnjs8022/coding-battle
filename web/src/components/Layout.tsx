import type { ReactNode } from 'react'
import { Link, Outlet, useMatch } from 'react-router'
import type { User } from '../api/types.ts'
import { useApi } from '../api/useApi.ts'
import { clearAuth, useAuthState } from '../auth/authStore.ts'
import { IconBattle, IconChevronRight, IconLogo, IconProblem } from './icons.tsx'

/**
 * 로그인한 뒤 보이는 화면의 공통 틀: 왼쪽 아이콘 레일(로고, 주 메뉴) + 오른쪽(얇은 헤더 + 본문).
 * 좁은 화면에서는 레일이 위쪽 가로 막대가 된다(styles/shell.css). 로그인과 없는 페이지 화면은 이 틀 밖에 있다.
 */
export function Layout() {
  const authState = useAuthState()
  // 저장된 토큰의 사용자가 서버에 아직 있는지 확인한다. (DB를 지우면 없을 수 있다. 그러면 401)
  const me = useApi<User>('/api/me')
  // 문제 화면과 대결 방은 "앱" 화면이다. 넓고 높은 화면에서 본문이 헤더 아래 남은 높이를 꽉 채우고, 판들이 안에서
  // 스크롤한다(is-app). 나머지 화면은 문서처럼 흐른다.
  const problemPage = useMatch('/problems/:slug') !== null
  const battlePage = useMatch('/battles/:id') !== null
  const inBattles = useMatch('/battles/*') !== null
  const app = problemPage || battlePage

  if (authState.status !== 'loggedIn') {
    return null // RequireAuth 안에서만 쓰므로 실제로는 오지 않는다.
  }
  // 응답이 오기 전에는 로그인할 때 저장한 닉네임을 보여 준다.
  const nickname = me.status === 'success' ? me.data.nickname : authState.auth.user.nickname
  const appClass = app ? ' is-app' : ''

  return (
    <div className={`app-shell${appClass}`}>
      <div className="app-rail">
        <Link to="/problems" className="app-logo logo-tile" aria-label="코테 대결 · 문제 목록">
          <IconLogo strokeWidth={2.2} />
        </Link>
        <nav aria-label="주 메뉴">
          <ul className="app-nav-list">
            <li>
              <NavItem to="/problems" label="문제" icon={<IconProblem size={18} strokeWidth={1.7} />} />
            </li>
            <li>
              <NavItem to="/battles" label="대결" icon={<IconBattle size={18} strokeWidth={1.7} />} />
            </li>
          </ul>
        </nav>
      </div>
      <div className="app-column">
        <header className="app-header">
          {/* 지금 있는 곳. 제목도 랜드마크도 아닌 글이다(화면의 h1은 각 화면이 그린다). 대결의 문제 이름은 넣지 않는다. */}
          <p className="app-crumbs">
            <Link to="/problems">코테 대결</Link>
            <IconChevronRight size={12} className="app-crumb-sep" />
            <span className="app-crumb-current">{inBattles ? '대결' : '문제'}</span>
          </p>
          <div className="app-user">
            <span className="app-nickname">{nickname}님</span>
            {/* 로그인 상태를 지우면 RequireAuth가 로그인 화면으로 보낸다. */}
            <button type="button" className="button button-secondary button-small" onClick={() => clearAuth()}>
              로그아웃
            </button>
          </div>
        </header>
        <main className={`app-main${appClass}`}>
          <Outlet />
        </main>
      </div>
    </div>
  )
}

/**
 * 레일의 메뉴 링크(아이콘 위, 이름 아래). 그 메뉴 아래의 화면이면(예: /battles/12의 "대결") 지금 메뉴로 표시한다.
 * 화면 읽기 프로그램에는 메뉴 화면 자체일 때 aria-current="page"(지금 페이지), 그 아래 화면일 때 "true"(지금 있는 메뉴)로
 * 알린다. 아래 화면에서 "page"라고 하면 그 링크가 지금 페이지라고 잘못 알리게 된다. 아니면 속성을 빼 둔다.
 */
function NavItem({ to, label, icon }: { to: string; label: string; icon: ReactNode }) {
  const exact = useMatch(to) !== null
  const inside = useMatch(`${to}/*`) !== null
  let current: 'page' | 'true' | undefined
  if (exact) {
    current = 'page'
  } else if (inside) {
    current = 'true'
  }
  return (
    <Link to={to} className="app-nav-link" aria-current={current}>
      {icon}
      <span>{label}</span>
    </Link>
  )
}
