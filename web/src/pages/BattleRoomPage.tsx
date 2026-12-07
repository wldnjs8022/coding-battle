import { useEffect } from 'react'
import { Link, useParams } from 'react-router'
import type { BattleView, CreateSubmissionResponse, ProblemDetail } from '../api/types.ts'
import { useApi } from '../api/useApi.ts'
import { useAuthState } from '../auth/authStore.ts'
import { BattleArena } from '../battle/BattleArena.tsx'
import type { Announcement, RoomState } from '../battle/battleRoomState.ts'
import type { ConnectionStatus } from '../battle/battleSocket.ts'
import { CancelledView, CountdownView, FinishedView, FinishingView } from '../battle/BattleStages.tsx'
import type { BattlePhase } from '../battle/battleView.ts'
import { useBattleRoom } from '../battle/useBattleRoom.ts'
import { WaitingRoom } from '../battle/WaitingRoom.tsx'
import { IconAlert } from '../components/icons.tsx'
import { preloadCodeEditor } from '../editor/loadCodeEditor.ts'

const PAGE_TITLES: Record<BattlePhase, string> = {
  waiting: '대결 방',
  countdown: '곧 시작',
  playing: '대결 중',
  finishing: '시간 끝',
  finished: '대결 결과',
  cancelled: '닫힌 방',
}

/** /battles/:id. 대결 하나의 화면이고, 상태에 따라 본문이 바뀐다. */
export function BattleRoomPage() {
  const { id = '' } = useParams()
  const battleId = /^[1-9]\d{0,15}$/.test(id) ? Number(id) : null
  if (battleId === null) {
    return <BattleNotFound />
  }
  // key가 바뀌면 React가 새로 마운트한다. 다른 대결로 가면 연결, 타이머, 코드 초안을 모두 새로 시작한다.
  return <BattleRoom key={battleId} battleId={battleId} />
}

function BattleNotFound() {
  return (
    <div className="page battle-stage battle-center">
      <title>대결을 찾을 수 없어요 · 코테 대결</title>
      <div className="card stage-card">
        <span className="icon-tile tone-neutral stage-icon" aria-hidden="true">
          <IconAlert />
        </span>
        <h1>대결을 찾을 수 없어요</h1>
        <p className="muted">없는 대결이거나, 내가 참가하지 않은 대결이에요.</p>
        <Link to="/battles" className="button button-primary">
          대결 로비로 돌아가기
        </Link>
      </div>
    </div>
  )
}

function BattleRoom({ battleId }: { battleId: number }) {
  // 대결의 코드 초안은 닉네임별로 저장한다(useDraft.ts). 이 화면은 RequireAuth 안에서만 그려지므로 늘 loggedIn이다.
  const authState = useAuthState()
  const nickname = authState.status === 'loggedIn' ? authState.auth.user.nickname : ''
  const room = useBattleRoom(battleId)
  const { state, phase } = room
  const { view, load } = state

  if (load.status === 'notFound') {
    return <BattleNotFound />
  }
  if (view === null || phase === null) {
    if (load.status === 'failed') {
      return (
        <div className="page battle-stage battle-load-failed">
          <title>대결 · 코테 대결</title>
          <p className="error-box" role="alert">
            {load.error.detail}
          </p>
          <button type="button" className="button button-secondary" onClick={room.retry}>
            다시 시도
          </button>
        </div>
      )
    }
    return (
      <p className="muted" role="status">
        대결을 불러오는 중…
      </p>
    )
  }

  const inProgress = phase === 'countdown' || phase === 'playing'
  // .battle-room은 단계가 바뀌어도 같은 요소로 남는다(알림 role=log와 연결 안내가 다시 마운트되지 않게). 단계는 data-phase로만
  // CSS에 알린다. 넓고 높은 화면에서는 <main>의 남은 높이를 채우는 세로 flex라서, 대결 중 화면(div.app-page.arena)이 그 높이를
  // 채운다. 다른 단계는 div.page 안에서 문서처럼 흐른다(styles/battle.css).
  return (
    <div className="battle-room" data-phase={phase}>
      <title>{`${PAGE_TITLES[phase]} · 코테 대결`}</title>
      <BattleAnnouncer items={state.announcements} />
      <ConnectionNotice status={state.connection} hidden={phase === 'finished' || phase === 'cancelled'} />

      {phase === 'waiting' && <WaitingRoom view={view} onReady={room.ready} onLeave={room.leave} />}
      {/* 카운트다운과 대결 중은 한 컴포넌트가 이어서 그린다. 카운트다운 동안 받기 시작한 문제 본문을 그대로 쓴다. */}
      {inProgress && (
        <InProgressStage
          view={view}
          offsetMs={state.offsetMs}
          messages={state.messages}
          phase={phase}
          nickname={nickname}
          onSubmit={room.submit}
          onOpenHint={room.openHint}
          onRequestAiHint={room.requestAiHint}
          onForfeit={room.forfeit}
          onRefresh={room.refresh}
          loadMessage={room.loadMessage}
        />
      )}
      {phase === 'finishing' && <FinishingView view={view} onRefresh={room.refresh} />}
      {phase === 'finished' && <FinishedView view={view} />}
      {phase === 'cancelled' && <CancelledView />}
    </div>
  )
}

interface InProgressStageProps {
  view: BattleView
  offsetMs: number
  messages: RoomState['messages']
  phase: 'countdown' | 'playing'
  nickname: string
  onSubmit: (code: string) => Promise<CreateSubmissionResponse>
  onOpenHint: () => Promise<void>
  onRequestAiHint: (code: string) => Promise<void>
  onForfeit: () => Promise<void>
  onRefresh: () => void
  loadMessage: (submissionId: number, signal: AbortSignal) => Promise<void>
}

/**
 * 둘 다 준비한 뒤(IN_PROGRESS). 시작 시각 전에는 카운트다운을, 그 뒤에는 대결 화면을 그린다.
 * 카운트다운이 나오자마자 문제 본문과 편집기를 미리 받아 둔다. 시작 시각에 바로 풀기 시작할 수 있게 하려는 것이다.
 */
function InProgressStage(props: InProgressStageProps) {
  const {
    view,
    offsetMs,
    messages,
    phase,
    nickname,
    onSubmit,
    onOpenHint,
    onRequestAiHint,
    onForfeit,
    onRefresh,
    loadMessage,
  } = props
  const problem = useApi<ProblemDetail>(`/api/problems/${encodeURIComponent(view.problem.slug)}`)

  useEffect(() => {
    preloadCodeEditor()
  }, [])

  if (phase === 'countdown') {
    return <CountdownView view={view} offsetMs={offsetMs} />
  }
  return (
    <BattleArena
      view={view}
      offsetMs={offsetMs}
      problem={problem}
      nickname={nickname}
      messages={messages}
      onSubmit={onSubmit}
      onOpenHint={onOpenHint}
      onRequestAiHint={onRequestAiHint}
      onForfeit={onForfeit}
      onRefresh={onRefresh}
      loadMessage={loadMessage}
    />
  )
}

/**
 * 상대의 소식, 내가 맞힌 것과 결과 상자에 나오지 않는 내 앞 제출의 판정, 대결의 시작·끝을 화면 읽기 프로그램에 알리는
 * 곳(눈에는 보이지 않는다). role="log"는 새로 붙은 줄만 차례로 읽는다. 같은 문장이 두 번 와도(상대가 두 번 틀렸다)
 * 줄이 새로 붙으므로 두 번 읽는다.
 */
function BattleAnnouncer({ items }: { items: readonly Announcement[] }) {
  return (
    <div className="visually-hidden" role="log">
      {items.map((item) => (
        <p key={item.id}>{item.text}</p>
      ))}
    </div>
  )
}

/**
 * 실시간 연결이 끊겼을 때의 안내. 처음 연결하는 동안(보통 1초도 안 걸린다)에는 띄우지 않는다.
 * 끊긴 동안에도 준비, 나가기, 제출, 힌트, 기권은 REST라서 된다. 다시 연결되면 뷰를 새로 받아 그사이 소식을 채운다.
 */
function ConnectionNotice({ status, hidden }: { status: ConnectionStatus; hidden: boolean }) {
  return (
    <div role="status" className="battle-connection">
      {status === 'lost' && !hidden && (
        <p className="notice">
          실시간 소식을 받지 못하고 있어요. 다시 연결하는 중이에요. 그동안 상대의 소식이 늦게 보일 수 있어요.
        </p>
      )}
    </div>
  )
}
