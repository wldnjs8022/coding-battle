import type { ReactNode } from 'react'
import { Navigate, useLocation } from 'react-router'
import { useAuthState } from './authStore.ts'

/**
 * 로그인한 사람에게만 children을 보여 주고, 아니면 로그인 화면으로 보낸다.
 * 로그아웃하거나 401을 받아 로그인 상태가 지워지면 이 컴포넌트가 다시 그려지면서 보낸다.
 */
export function RequireAuth({ children }: { children: ReactNode }) {
  const authState = useAuthState()
  const location = useLocation()

  if (authState.status === 'loggedIn') {
    return children
  }

  const to = authState.status === 'expired' ? '/login?expired=1' : '/login'
  // 로그인한 뒤 원래 보던 화면으로 돌아올 수 있게 지금 주소를 넘긴다. (LoginPage가 읽는다)
  const from = location.pathname + location.search
  return <Navigate to={to} replace state={{ from }} />
}
