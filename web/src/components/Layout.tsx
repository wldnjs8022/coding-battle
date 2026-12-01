import { Link, Outlet, useMatch } from 'react-router'
import type { User } from '../api/types.ts'
import { useApi } from '../api/useApi.ts'
import { clearAuth, useAuthState } from '../auth/authStore.ts'

/** 로그인한 뒤 보이는 화면의 공통 틀: 위쪽 헤더 + 아래 본문 */
export function Layout() {
  const authState = useAuthState()
  // 저장된 토큰의 사용자가 서버에 아직 있는지 확인한다. (DB를 지우면 없을 수 있다. 그러면 401)
  const me = useApi<User>('/api/me')
  // 문제 화면은 본문과 편집기를 나란히 놓으므로 헤더와 본문을 더 넓게 쓴다.
  const wide = useMatch('/problems/:slug') !== null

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
          <Link to="/problems" className="brand">
            코테 대결
          </Link>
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
