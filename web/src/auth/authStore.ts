import { useSyncExternalStore } from 'react'
import type { LoginResponse } from '../api/types.ts'

// 로그인 상태를 들고 있는 작은 저장소.
// - sessionStorage에 저장한다. 새로고침해도 남고, 탭마다 따로라서 탭 두 개에 서로 다른 닉네임으로
//   로그인해 혼자 대결할 수 있다. (localStorage는 모든 탭이 함께 써서, 새로고침한 탭이
//   다른 탭에서 마지막에 로그인한 닉네임으로 바뀌어 버린다)
// - 메모리에도 한 벌 들고 있고, 바뀌면 구독한 컴포넌트를 다시 그린다.
// - React 밖(api 모듈)에서도 읽고 바꿀 수 있다.

const STORAGE_KEY = 'coding-battle.auth'

/** 로그인에 성공하면 받는 값을 그대로 저장한다. */
export type Auth = LoginResponse

export type AuthState =
  | { status: 'loggedIn'; auth: Auth }
  | { status: 'loggedOut' }
  // 토큰 시간이 지났거나 서버가 401로 거절했다. 로그인 화면에서 안내 문구를 띄운다.
  | { status: 'expired' }

const LOGGED_OUT: AuthState = { status: 'loggedOut' }
const EXPIRED: AuthState = { status: 'expired' }

let state: AuthState = readStorage()
const listeners = new Set<() => void>()

function readStorage(): AuthState {
  try {
    const raw = sessionStorage.getItem(STORAGE_KEY)
    if (raw === null) {
      return LOGGED_OUT
    }
    const auth = JSON.parse(raw) as Auth | null
    if (typeof auth?.token !== 'string' || typeof auth.user?.nickname !== 'string') {
      return LOGGED_OUT
    }
    return isExpired(auth) ? EXPIRED : { status: 'loggedIn', auth }
  } catch {
    // 개발자 도구에서 손으로 고쳐 JSON이 깨졌거나, 브라우저가 저장소를 막은 경우. 로그인 안 한 것으로 본다.
    return LOGGED_OUT
  }
}

/** auth를 저장한다. null이면 지운다. */
function writeStorage(auth: Auth | null) {
  try {
    if (auth === null) {
      sessionStorage.removeItem(STORAGE_KEY)
    } else {
      sessionStorage.setItem(STORAGE_KEY, JSON.stringify(auth))
    }
  } catch {
    // 브라우저가 저장소를 막았으면 메모리에만 들고 있는다. 로그인은 되고, 새로고침하면 풀릴 뿐이다.
  }
}

function isExpired(auth: Auth): boolean {
  const expiresAt = Date.parse(auth.expiresAt)
  return Number.isNaN(expiresAt) || expiresAt <= Date.now()
}

function setState(next: AuthState) {
  state = next
  listeners.forEach((listener) => listener())
}

/** 로그인에 성공했을 때 부른다. */
export function saveAuth(auth: Auth) {
  writeStorage(auth)
  setState({ status: 'loggedIn', auth })
}

/** 로그아웃 버튼을 눌렀을 때 부른다. */
export function clearAuth() {
  writeStorage(null)
  setState(LOGGED_OUT)
}

/** 서버가 토큰을 401로 거절했을 때 api 모듈이 부른다. */
export function expireAuth() {
  writeStorage(null)
  setState(EXPIRED)
}

/** API 요청에 붙일 토큰. 로그인하지 않았거나 시간이 지났으면 null. */
export function getToken(): string | null {
  if (state.status === 'loggedIn' && !isExpired(state.auth)) {
    return state.auth.token
  }
  return null
}

function subscribe(listener: () => void) {
  listeners.add(listener)
  return () => {
    listeners.delete(listener)
  }
}

function getSnapshot(): AuthState {
  return state
}

/** 컴포넌트에서 로그인 상태를 읽는다. 상태가 바뀌면 컴포넌트가 다시 그려진다. */
export function useAuthState(): AuthState {
  return useSyncExternalStore(subscribe, getSnapshot)
}
