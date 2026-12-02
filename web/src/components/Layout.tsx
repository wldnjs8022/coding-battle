import { Link, Outlet, useMatch } from 'react-router'
import type { User } from '../api/types.ts'
import { useApi } from '../api/useApi.ts'
import { clearAuth, useAuthState } from '../auth/authStore.ts'

/** 로그인한 뒤 보이는 화면의 공통 틀: 위쪽 헤더 + 아래 본문 */
export function Layout() {
  const authState = useAuthState()
  // 저장된 토큰의 사용자가 서버에 아직 있는지 확인한다. (DB를 지우면 없을 수 있다. 그러면 401)
  const me = useApi<User>('/api/me')
  // 문제 화면과 대결 화면은 본문과 편집기를 나란히 놓으므로 헤더와 본문을 더 넓게 쓴다.
  const problemPage = useMatch('/problems/:slug') !== null
  const battlePage = useMatch('/battles/:id') !== null
  const wide = problemPage || battlePage

  if (authState.status !== 'loggedIn') {
    return null // RequireAuth 안에서만 쓰므로 실제로는 오지 않는다.
  }
  // 응답이 오기 전에는 로그인할 때 저장한 닉네임을 보여 준다.
  const nickname = me.status === 'success' ? me.data.nickname : authState.auth.user.nickname
  const widthClass = wide ? ' is-wide' : ''

  return (
    <>
      <header className="site-header">
        <div className={`site-header-inner${widthClass}`}>
          <div className="site-nav-group">
            <Link to="/problems" className="brand">
              코테 대결
            </Link>
            <nav aria-label="주 메뉴">
              <ul className="site-nav">
                <li>
                  <NavItem to="/problems" label="문제" />
                </li>
                <li>
                  <NavItem to="/battles" label="대결" />
                </li>
              </ul>
            </nav>
          </div>
          <div className="user-menu">
            <span className="nickname">{nickname}님</span>
            {/* 로그인 상태를 지우면 RequireAuth가 로그인 화면으로 보낸다. */}
            <button type="button" className="button button-secondary" onClick={() => clearAuth()}>
              로그아웃
            </button>
          </div>
        </div>
      </header>
      <main className={`container${widthClass}`}>
        <Outlet />
      </main>
    </>
  )
}

/**
 * 헤더의 메뉴 링크. 그 메뉴 아래의 화면이면(예: /battles/12의 "대결") 밑줄로 표시한다.
 * 화면 읽기 프로그램에는 메뉴 화면 자체일 때 aria-current="page"(지금 페이지), 그 아래 화면일 때 "true"(지금 있는 메뉴)로
 * 알린다. 아래 화면에서 "page"라고 하면 그 링크가 지금 페이지라고 잘못 알리게 된다.
 */
function NavItem({ to, label }: { to: string; label: string }) {
  const exact = useMatch(to) !== null
  const inside = useMatch(`${to}/*`) !== null
  let current: 'page' | 'true' | undefined
  if (exact) {
    current = 'page'
  } else if (inside) {
    current = 'true'
  }
  return (
    <Link to={to} className="site-nav-link" aria-current={current}>
      {label}
    </Link>
  )
}
