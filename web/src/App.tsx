import { Navigate, Route, Routes } from 'react-router'
import { RequireAuth } from './auth/RequireAuth.tsx'
import { Layout } from './components/Layout.tsx'
import { LoginPage } from './pages/LoginPage.tsx'
import { NotFoundPage } from './pages/NotFoundPage.tsx'
import { ProblemDetailPage } from './pages/ProblemDetailPage.tsx'
import { ProblemListPage } from './pages/ProblemListPage.tsx'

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
      </Route>

      <Route path="*" element={<NotFoundPage />} />
    </Routes>
  )
}
