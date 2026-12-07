import { type SubmitEvent, useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { activeBattleIdOf, createBattle, joinBattle } from '../api/battles.ts'
import { type ApiError, toApiError } from '../api/client.ts'
import type { ProblemSummary } from '../api/types.ts'
import { useApi } from '../api/useApi.ts'
import { IconBattle, IconUser } from '../components/icons.tsx'

// 서버가 만드는 초대 코드는 6자리 영문 대문자와 숫자다. 대소문자는 가리지 않으므로 대문자로 바꿔 검사한다.
// 어떤 글자를 쓰는지(0, O, 1, I는 빠진다)는 서버만 알면 된다. 없는 코드는 서버가 INVITE_CODE_NOT_FOUND로 알려 준다.
const INVITE_CODE_PATTERN = /^[A-Z0-9]{6}$/

/** 무작위로 고르기를 뜻하는 select의 값 */
const RANDOM_PROBLEM = ''

/** /battles. 방을 만들거나 초대 코드로 들어간다. 들어가면 그 대결의 화면(/battles/:id)으로 간다. */
export function BattleLobbyPage() {
  const navigate = useNavigate()
  const problems = useApi<ProblemSummary[]>('/api/problems')

  const [problemSlug, setProblemSlug] = useState(RANDOM_PROBLEM)
  const [creating, setCreating] = useState(false)
  const [createError, setCreateError] = useState<ApiError | null>(null)

  const [inviteCode, setInviteCode] = useState('')
  const [codeError, setCodeError] = useState<string | null>(null)
  const [joining, setJoining] = useState(false)
  const [joinError, setJoinError] = useState<ApiError | null>(null)

  async function handleCreate(event: SubmitEvent<HTMLFormElement>) {
    event.preventDefault()
    if (creating) {
      return
    }
    setCreating(true)
    setCreateError(null)
    try {
      const view = await createBattle(problemSlug === RANDOM_PROBLEM ? null : problemSlug)
      void navigate(`/battles/${view.id}`)
    } catch (error) {
      setCreateError(toApiError(error))
      setCreating(false)
    }
  }

  async function handleJoin(event: SubmitEvent<HTMLFormElement>) {
    event.preventDefault()
    if (joining) {
      return
    }
    const normalized = inviteCode.trim().toUpperCase()
    if (!INVITE_CODE_PATTERN.test(normalized)) {
      setCodeError('초대 코드 6자리를 입력해 주세요.')
      return
    }
    setCodeError(null)
    setJoining(true)
    setJoinError(null)
    try {
      const view = await joinBattle(normalized)
      void navigate(`/battles/${view.id}`)
    } catch (error) {
      setJoinError(toApiError(error))
      setJoining(false)
    }
  }

  return (
    <div className="page lobby-page">
      <title>대결 · 코테 대결</title>
      <h1>대결</h1>
      <p className="muted lobby-intro">
        방을 만들고 초대 코드를 상대에게 알려 주거나, 받은 초대 코드로 들어가요. 둘 다 준비하면 대결이 시작되고, 점수가
        낮은 쪽이 이겨요. 탭 두 개에 서로 다른 닉네임으로 로그인하면 혼자서도 해 볼 수 있어요.
      </p>

      {/* 두 카드는 넓으면 나란히, 좁으면 위아래로 놓는다. 버튼은 카드 맨 아래에 맞춘다. 한 카드에 에러 상자가 생기면 높이를
          맞추지 않고 각 버튼을 제 내용 바로 아래에 둔다(styles/battle.css). */}
      <div className="lobby-grid">
        <section className="card lobby-card" aria-labelledby="create-title">
          <div className="lobby-card-head">
            <span className="icon-tile tone-accent" aria-hidden="true">
              <IconBattle />
            </span>
            <h2 id="create-title" className="section-title">
              방 만들기
            </h2>
          </div>
          <form className="lobby-form" onSubmit={handleCreate}>
            <label htmlFor="battle-problem">문제</label>
            <select
              id="battle-problem"
              className="input"
              value={problemSlug}
              onChange={(event) => setProblemSlug(event.target.value)}
              aria-describedby="battle-problem-hint"
            >
              <option value={RANDOM_PROBLEM}>무작위로 고르기</option>
              {problems.status === 'success' &&
                problems.data.map((problem) => (
                  <option key={problem.slug} value={problem.slug}>
                    {problem.title}
                  </option>
                ))}
            </select>
            <p id="battle-problem-hint" className={problems.status === 'error' ? 'field-error' : 'field-hint'}>
              {problems.status === 'error'
                ? '문제 목록을 불러오지 못했어요. 무작위로는 만들 수 있어요.'
                : '문제는 대결이 시작될 때 두 사람에게 열려요.'}
            </p>
            {createError !== null && <LobbyError error={createError} />}
            <div className="lobby-submit">
              <button type="submit" className="button button-primary" aria-disabled={creating}>
                {creating ? '만드는 중…' : '방 만들기'}
              </button>
            </div>
          </form>
        </section>

        <section className="card lobby-card" aria-labelledby="join-title">
          <div className="lobby-card-head">
            <span className="icon-tile tone-neutral" aria-hidden="true">
              <IconUser />
            </span>
            <h2 id="join-title" className="section-title">
              초대 코드로 들어가기
            </h2>
          </div>
          <form className="lobby-form" onSubmit={handleJoin} noValidate>
            <label htmlFor="invite-code">초대 코드</label>
            <input
              id="invite-code"
              className="input invite-input"
              value={inviteCode}
              onChange={(event) => {
                setInviteCode(event.target.value)
                setCodeError(null)
              }}
              maxLength={6}
              autoComplete="off"
              autoCapitalize="characters"
              spellCheck={false}
              aria-invalid={codeError !== null}
              aria-describedby="invite-code-message"
            />
            <p id="invite-code-message" className={codeError ? 'field-error' : 'field-hint'} aria-live="polite">
              {codeError ?? '6자리 영문과 숫자예요. 대소문자는 가리지 않아요.'}
            </p>
            {joinError !== null && <LobbyError error={joinError} />}
            <div className="lobby-submit">
              <button type="submit" className="button button-primary" aria-disabled={joining}>
                {joining ? '들어가는 중…' : '들어가기'}
              </button>
            </div>
          </form>
        </section>
      </div>
    </div>
  )
}

/**
 * 방을 만들거나 들어가다 난 에러. 이미 다른 대결에 참여 중이면(ALREADY_IN_BATTLE) 그 대결로 가는 링크를 함께 준다.
 * 한 사람은 끝나지 않은 대결에 하나만 들어갈 수 있고, 탭을 닫았다면 이 링크가 그 대결로 돌아가는 길이다.
 */
function LobbyError({ error }: { error: ApiError }) {
  const battleId = activeBattleIdOf(error)
  return (
    <div className="error-box" role="alert">
      <p>{error.detail}</p>
      {battleId !== null && <Link to={`/battles/${battleId}`}>참여 중인 대결로 가기</Link>}
    </div>
  )
}
