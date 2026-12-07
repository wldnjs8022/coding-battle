import { expireAuth, getToken } from '../auth/authStore.ts'
import type {
  CreateSubmissionRequest,
  CreateSubmissionResponse,
  ErrorResponse,
  LoginRequest,
  LoginResponse,
  PracticeHint,
  Submission,
} from './types.ts'

/** API 호출이 실패하면 항상 이 에러가 난다. detail은 화면에 그대로 보여 줘도 된다. */
export class ApiError extends Error {
  /** HTTP 상태 코드. 개발 서버(5173)에도 닿지 못했으면 0 */
  readonly status: number
  /** 서버가 보낸 code (예: PROBLEM_NOT_FOUND). api 서버의 응답이 없으면 NETWORK_ERROR, 형식이 다르면 UNKNOWN_ERROR */
  readonly code: string
  readonly detail: string
  /**
   * 에러 본문에 type, title, status, detail, instance, code 말고 더 들어 있던 값(RFC 9457의 확장 멤버).
   * 예: ALREADY_IN_BATTLE의 battleId. 없으면 빈 객체다.
   */
  readonly extensions: Readonly<Record<string, unknown>>

  constructor(status: number, code: string, detail: string, extensions: Record<string, unknown> = {}) {
    super(detail)
    this.name = 'ApiError'
    this.status = status
    this.code = code
    this.detail = detail
    this.extensions = extensions
  }
}

/** problem+json 본문의 기본 필드. 이것 말고 더 있는 값은 ApiError.extensions에 담는다. */
const STANDARD_ERROR_FIELDS = new Set(['type', 'title', 'status', 'detail', 'instance', 'code'])

interface RequestOptions {
  method?: 'GET' | 'POST'
  /** JSON으로 바꿔서 보낼 값 */
  body?: unknown
  signal?: AbortSignal
  /** false면 토큰을 붙이지 않고, 401을 받아도 로그인 상태를 건드리지 않는다. (로그인 요청용) */
  withAuth?: boolean
}

/**
 * JSON API를 호출한다.
 * - 로그인돼 있으면 Authorization: Bearer 헤더를 붙인다.
 * - 실패하면 problem+json 응답을 읽어 ApiError로 던진다.
 * - 401이면 로그인 상태를 지운다. 그러면 RequireAuth가 /login?expired=1로 보낸다.
 */
export async function apiFetch<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const { method = 'GET', body, signal, withAuth = true } = options

  const headers: Record<string, string> = { Accept: 'application/json, application/problem+json' }
  if (body !== undefined) {
    headers['Content-Type'] = 'application/json'
  }
  const token = withAuth ? getToken() : null
  if (token !== null) {
    headers.Authorization = `Bearer ${token}`
  }

  let response: Response
  try {
    response = await fetch(path, {
      method,
      headers,
      body: body === undefined ? undefined : JSON.stringify(body),
      signal,
    })
  } catch (error) {
    // 화면을 떠나서 취소한 요청이면 그대로 던진다. 부른 쪽에서 무시한다.
    if (signal?.aborted) {
      throw error
    }
    throw new ApiError(0, 'NETWORK_ERROR', '서버에 연결할 수 없어요. 잠시 후 다시 시도해 주세요.')
  }

  if (!response.ok) {
    const error = await readError(response)
    if (response.status === 401 && withAuth) {
      expireAuth()
    }
    throw error
  }
  return (await response.json()) as T
}

async function readError(response: Response): Promise<ApiError> {
  const contentType = response.headers.get('Content-Type') ?? ''
  if (contentType.includes('json')) {
    try {
      const body = (await response.json()) as Partial<ErrorResponse> & Record<string, unknown>
      if (body.code && body.detail) {
        const extensions = Object.fromEntries(
          Object.entries(body).filter(([name]) => !STANDARD_ERROR_FIELDS.has(name)),
        )
        return new ApiError(response.status, body.code, body.detail, extensions)
      }
    } catch {
      // 본문이 JSON이 아니면 아래 기본 메시지를 쓴다.
    }
  }
  // problem+json이 아닌 응답. api 서버가 꺼져 있으면 Vite 개발 서버의 프록시가 본문 없는 502를 돌려준다.
  if (response.status === 502) {
    return new ApiError(502, 'NETWORK_ERROR', 'api 서버에 연결할 수 없어요. api 서버가 켜져 있는지 확인해 주세요.')
  }
  return new ApiError(
    response.status,
    'UNKNOWN_ERROR',
    `서버 응답을 처리하지 못했어요. 잠시 후 다시 시도해 주세요. (HTTP ${response.status})`,
  )
}

/** catch로 받은 값을 화면에 보여 줄 수 있는 ApiError로 바꾼다. */
export function toApiError(error: unknown): ApiError {
  if (error instanceof ApiError) {
    return error
  }
  return new ApiError(0, 'UNKNOWN_ERROR', '알 수 없는 오류가 났어요. 잠시 후 다시 시도해 주세요.')
}

/** 닉네임으로 로그인한다. 처음 보는 닉네임이면 서버가 사용자를 새로 만든다. */
export function login(nickname: string): Promise<LoginResponse> {
  const body: LoginRequest = { nickname }
  return apiFetch<LoginResponse>('/api/auth/login', { method: 'POST', body, withAuth: false })
}

/**
 * 코드를 제출한다. 서버는 저장만 하고 바로 답한다. 채점 결과는 getSubmission으로 물어본다.
 * 끝나지 않은 대결에 참여하는 동안에는 어느 문제든 409(PRACTICE_SUBMISSIONS_LOCKED)이고, 서버는 아무것도 저장하지 않는다(물어볼
 * 제출 id도 없다). 그 대결의 id가 battleId로 온다(activeBattleIdOf). 연습 문제가 대결의 문제와 같아서, 막지 않으면 대결의 문제를
 * 여기서 먼저 내 보고 맞힌 코드만 대결에 내어 틀린 제출의 벌점을 피할 수 있기 때문이다.
 */
export function createSubmission(request: CreateSubmissionRequest): Promise<CreateSubmissionResponse> {
  return apiFetch<CreateSubmissionResponse>('/api/submissions', { method: 'POST', body: request })
}

/** 내 제출 하나를 코드, 채점 결과와 함께 가져온다. */
export function getSubmission(id: number, signal?: AbortSignal): Promise<Submission> {
  return apiFetch<Submission>(`/api/submissions/${id}`, { signal })
}

/**
 * 연습 화면의 글 힌트 한 단계를 가져온다. 벌점은 없다.
 * 한 번에 한 단계만 받는 것은 열 때마다 서버가 대결 참여 여부를 확인하게 하려는 것이다(둘을 미리 받아 두었다가 대결 중에
 * 읽을 수 없게). 대결에 참여하는 동안에는 409(PRACTICE_HINTS_LOCKED)이고, 그 대결의 id가 battleId로 온다(activeBattleIdOf).
 */
export function getPracticeHint(slug: string, level: number, signal?: AbortSignal): Promise<PracticeHint> {
  return apiFetch<PracticeHint>(`/api/problems/${encodeURIComponent(slug)}/hints/${level}`, { signal })
}
