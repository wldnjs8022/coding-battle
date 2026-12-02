import { lazy, Suspense } from 'react'
import { Navigate, Route, Routes } from 'react-router'
import { RequireAuth } from './auth/RequireAuth.tsx'
import { Layout } from './components/Layout.tsx'
import { BattleLobbyPage } from './pages/BattleLobbyPage.tsx'
import { LoginPage } from './pages/LoginPage.tsx'
import { NotFoundPage } from './pages/NotFoundPage.tsx'
import { ProblemDetailPage } from './pages/ProblemDetailPage.tsx'
import { ProblemListPage } from './pages/ProblemListPage.tsx'

// 대결 방 화면은 WebSocket(STOMP) 클라이언트까지 함께 받아야 해서, 처음 들어갈 때 따로 받는다. 다른 화면은 받지 않는다.
// 받지 못하면(예: 화면을 열어 둔 채 다시 빌드해서 파일 이름이 바뀌었다) lazy가 던지는 에러가 앱 전체를 지워 빈 화면이
// 된다. 그래서 그 자리에만 안내 문구를 보여 준다. 헤더는 그대로 남는다.
const BattleRoomPage = lazy(() =>
  import('./pages/BattleRoomPage.tsx').then(
    (module) => ({ default: module.BattleRoomPage }),
    (error: unknown) => {
      console.error(error)
      return { default: PageLoadFailed }
    },
  ),
)

function PageLoadFailed() {
  return (
    <p className="error-box" role="alert">
      화면을 불러오지 못했어요. 새로고침해 주세요.
    </p>
  )
}

/** 주소별로 어떤 화면을 보여 줄지 정한다. */
export function App() {
  return (
    <Routes>
      <Route path="/" element={<Navigate to="/problems" replace />} />
      <Route path="/login" element={<LoginPage />} />

      {/* 여기 안의 화면은 로그인해야 볼 수 있고, 헤더가 붙는다. */}
      <Route
        element={
          <RequireAuth>
            <Layout />
          </RequireAuth>
        }
      >
        <Route path="/problems" element={<ProblemListPage />} />
        <Route path="/problems/:slug" element={<ProblemDetailPage />} />
        <Route path="/battles" element={<BattleLobbyPage />} />
        <Route
          path="/battles/:id"
          element={
            <Suspense
              fallback={
                <p className="muted" role="status">
                  불러오는 중…
                </p>
              }
            >
              <BattleRoomPage />
            </Suspense>
          }
        />
      </Route>

      <Route path="*" element={<NotFoundPage />} />
    </Routes>
  )
}
