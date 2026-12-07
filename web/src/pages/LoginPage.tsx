import { type SubmitEvent, useState } from 'react'
import { Navigate, useLocation, useSearchParams } from 'react-router'
import { login, toApiError } from '../api/client.ts'
import { saveAuth, useAuthState } from '../auth/authStore.ts'
import { IconLogo } from '../components/icons.tsx'

// 서버와 같은 규칙: 앞뒤 공백을 뺀 뒤 2~20자의 한글 음절, 영문, 숫자, _
const NICKNAME_PATTERN = /^[가-힣A-Za-z0-9_]{2,20}$/
const NICKNAME_RULE_MESSAGE = '닉네임은 2~20자의 한글, 영문, 숫자, _만 쓸 수 있어요.'

export function LoginPage() {
  const authState = useAuthState()
  const location = useLocation()
  const [searchParams] = useSearchParams()
  const [nickname, setNickname] = useState('')
  const [nicknameError, setNicknameError] = useState<string | null>(null)
  const [submitError, setSubmitError] = useState<string | null>(null)
  const [submitting, setSubmitting] = useState(false)

  // 이미 로그인돼 있으면 원래 가려던 곳으로 보낸다.
  // 로그인에 성공했을 때도 saveAuth로 상태가 바뀌어 여기로 와서 이동한다.
  if (authState.status === 'loggedIn') {
    return <Navigate to={redirectPath(location.state)} replace />
  }

  async function handleSubmit(event: SubmitEvent<HTMLFormElement>) {
    event.preventDefault()
    const trimmed = nickname.trim()
    if (!NICKNAME_PATTERN.test(trimmed)) {
      setNicknameError(NICKNAME_RULE_MESSAGE)
      return
    }

    setNicknameError(null)
    setSubmitError(null)
    setSubmitting(true)
    try {
      saveAuth(await login(trimmed))
    } catch (error) {
      const apiError = toApiError(error)
      if (apiError.status === 400) {
        setNicknameError(apiError.detail)
      } else {
        setSubmitError(apiError.detail)
      }
      setSubmitting(false)
    }
  }

  const expired = searchParams.get('expired') === '1'

  // 로그인 화면은 레일과 헤더가 있는 틀(Layout) 밖에 있다. 가운데 카드 하나: 로고와 이름, 한 줄 설명, 닉네임 입력.
  return (
    <main className="center-page">
      <title>로그인 · 코테 대결</title>
      <div className="card center-card">
        <div className="center-card-brand">
          {/* 장식이다(아이콘은 aria-hidden). 앱 이름은 옆의 h1이 말한다. */}
          <span className="logo-tile">
            <IconLogo strokeWidth={2.2} />
          </span>
          <h1 className="card-title">코테 대결</h1>
        </div>
        <p className="muted center-card-lead">닉네임만 정하면 바로 시작할 수 있어요.</p>

        {expired && (
          <p className="notice" role="status">
            로그인이 만료됐어요. 다시 로그인해 주세요.
          </p>
        )}

        <form className="login-form" onSubmit={handleSubmit}>
          <label htmlFor="nickname">닉네임</label>
          <input
            id="nickname"
            className="input"
            value={nickname}
            onChange={(event) => {
              setNickname(event.target.value)
              setNicknameError(null)
            }}
            autoComplete="username"
            autoCapitalize="none"
            spellCheck={false}
            autoFocus
            aria-invalid={nicknameError !== null}
            aria-describedby="nickname-message"
          />
          <p id="nickname-message" className={nicknameError ? 'field-error' : 'field-hint'} aria-live="polite">
            {nicknameError ?? '2~20자의 한글, 영문, 숫자, _'}
          </p>

          {submitError && (
            <p className="error-box" role="alert">
              {submitError}
            </p>
          )}

          <button type="submit" className="button button-primary login-submit" disabled={submitting}>
            {submitting ? '들어가는 중…' : '시작하기'}
          </button>
        </form>
      </div>
    </main>
  )
}

/** RequireAuth가 넘겨 준 원래 주소. 없으면 문제 목록. */
function redirectPath(state: unknown): string {
  if (typeof state === 'object' && state !== null && 'from' in state && typeof state.from === 'string') {
    return state.from
  }
  return '/problems'
}
