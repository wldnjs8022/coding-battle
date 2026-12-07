import { useRef, useState } from 'react'
import { toApiError } from '../api/client.ts'
import type { BattleParticipant, BattleRules, BattleView } from '../api/types.ts'
import { IconAlert, IconCheck, IconCopy, IconUser } from '../components/icons.tsx'
import { formatDuration } from './battleText.ts'
import { useFocusIfLost } from './useFocusIfLost.ts'

/**
 * 나가기 전에 묻는 말. 그대로 일어날 일만 말한다. 상대가 없으면 방만 닫힌다. 내가 이미 준비했으면 이 창이 떠 있는
 * 사이에 상대가 (들어와) 준비해 대결이 시작될 수 있다(창이 떠 있는 동안에는 그 소식이 화면에 반영되지 않는다). 그때
 * 서버는 나가기를 거절하고(409) 화면은 카운트다운(이미 시작 시각이 지났으면 대결 화면)으로 바뀐다. 준비하지 않았으면
 * 대결이 시작될 수 없으니 그 말은 넣지 않는다.
 */
function leaveQuestion(view: BattleView): string {
  const { me, opponent } = view
  const closes = opponent === null ? '나가면 방이 닫혀요.' : '나가면 방이 닫혀서 상대도 이 방에서 나가게 돼요.'
  if (!me.ready) {
    return `${closes} 나갈까요?`
  }
  const opponentReadies = opponent === null ? '상대가 들어와 준비해' : '상대가 준비해'
  return `${closes} 그사이 ${opponentReadies} 대결이 시작되면 나가지 않고 대결을 시작해요. 나갈까요?`
}

interface WaitingRoomProps {
  view: BattleView
  onReady: () => Promise<void>
  /** 시작 전에 나가기(POST /leave). 방이 닫힌다(CANCELLED). 그사이 시작했으면 서버가 거절한다(409). */
  onLeave: () => Promise<void>
}

/** 시작 전(WAITING) 화면: 초대 코드, 두 참가자의 준비 상태, 규칙, 준비와 나가기 버튼. */
export function WaitingRoom({ view, onReady, onLeave }: WaitingRoomProps) {
  const headingRef = useRef<HTMLHeadingElement>(null)
  useFocusIfLost(headingRef)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const { me, opponent } = view

  /** 버튼 하나의 요청을 보낸다. 성공하면 서버의 뷰가 화면을 바꾼다. */
  async function run(action: () => Promise<void>) {
    setBusy(true)
    setError(null)
    try {
      await action()
    } catch (caught) {
      setError(toApiError(caught).detail)
    } finally {
      setBusy(false)
    }
  }

  function ready() {
    // 버튼은 포커스를 지키려고 aria-disabled로만 막아 둔다. 막힌 동안 누른 것은 무시한다.
    if (!busy && !me.ready) {
      void run(onReady)
    }
  }

  function leave() {
    if (!busy && window.confirm(leaveQuestion(view))) {
      void run(onLeave)
    }
  }

  let readyNote = '준비하면 취소할 수 없어요. 둘 다 준비하면 바로 시작해요.'
  if (me.ready) {
    readyNote =
      opponent === null ? '준비했어요. 상대가 들어와 준비하면 시작해요.' : '준비했어요. 상대가 준비하면 바로 시작해요.'
  }

  // 넓은 화면: 왼쪽에 초대 코드, 참가자, 버튼을 위에서 아래로, 오른쪽에 규칙. 좁은 화면: 모두 한 줄로 쌓는다.
  // 읽는 순서(DOM 순서)는 넓이와 상관없이 같다. 대결의 문제는 시작할 때 열리므로 여기에는 문제 이름을 쓰지 않는다.
  return (
    <div className="page battle-stage waiting-page">
      <h1 ref={headingRef} tabIndex={-1}>
        대결 방
      </h1>
      <div className="waiting-layout">
        <div className="waiting-main">
          <InviteCode code={view.inviteCode} />

          <section className="card players-card" aria-labelledby="players-title">
            <h2 id="players-title" className="section-title">
              참가자
            </h2>
            <ul className="player-list">
              <PlayerRow participant={me} isMe />
              {opponent === null ? (
                <li className="player-row is-empty">
                  <span className="avatar avatar-lg avatar-empty" aria-hidden="true">
                    <IconUser size={14} />
                  </span>
                  <span className="in-progress">상대를 기다리는 중…</span>
                </li>
              ) : (
                <PlayerRow participant={opponent} isMe={false} />
              )}
            </ul>
          </section>

          <div className="waiting-controls">
            <div className="battle-actions">
              {/* 준비한 뒤에도 같은 버튼을 남겨 둔다. 사라지면 키보드 포커스가 페이지 맨 앞으로 튄다. */}
              <button type="button" className="button button-primary" onClick={ready} aria-disabled={busy || me.ready}>
                {me.ready ? '준비했어요' : '준비'}
              </button>
              <button type="button" className="button button-danger" onClick={leave} aria-disabled={busy}>
                나가기
              </button>
            </div>
            <p className="field-hint" role="status">
              {readyNote}
            </p>
            {error !== null && (
              <p className="error-box" role="alert">
                {error}
              </p>
            )}
          </div>
        </div>

        <RulesSummary rules={view.rules} />
      </div>
    </div>
  )
}

/**
 * 초대 코드와 복사 버튼. 코드는 0, O, 1, I처럼 헷갈리는 글자를 쓰지 않는 6자리다.
 * 화면 읽기 프로그램은 "AB3K9Z"를 한 단어로 읽으려 하므로 한 글자씩 띄운 글을 따로 둔다.
 */
function InviteCode({ code }: { code: string }) {
  const [copyState, setCopyState] = useState<'idle' | 'copied' | 'failed'>('idle')

  async function copy() {
    try {
      await navigator.clipboard.writeText(code)
      setCopyState('copied')
    } catch {
      // 브라우저가 클립보드를 막았다(권한, http 주소 등). 코드는 화면에 있으니 직접 고르면 된다.
      setCopyState('failed')
    }
  }

  let note = '상대에게 이 코드를 알려 주세요. 상대는 대결 로비에서 코드를 넣고 들어와요.'
  if (copyState === 'copied') {
    note = '복사했어요. 상대에게 보내 주세요.'
  } else if (copyState === 'failed') {
    note = '복사하지 못했어요. 코드를 직접 골라 복사해 주세요.'
  }

  // 코드는 고를 수 있는 글자로 둔다(user-select를 막지 않는다). 복사하지 못하면 직접 골라 복사하라고 안내하기 때문이다.
  // 복사한 뒤에는 버튼의 그림이 체크로, 복사하지 못했으면 경고 그림으로 바뀌고 안내도 안내 색으로 보인다(색만으로 알리지 않는다).
  // 안내는 늘 같은 role=status 요소이고 클래스와 글자만 바뀐다.
  return (
    <section className="card invite-card" aria-labelledby="invite-title">
      <h2 id="invite-title" className="section-title">
        초대 코드
      </h2>
      <div className="invite-row">
        <p className="invite-code">
          <span aria-hidden="true">{code}</span>
          <span className="visually-hidden">{[...code].join(' ')}</span>
        </p>
        <button type="button" className="button button-secondary" onClick={copy}>
          {copyState === 'copied' ? <IconCheck /> : copyState === 'failed' ? <IconAlert /> : <IconCopy />}
          복사
        </button>
      </div>
      <p className={copyState === 'failed' ? 'field-hint invite-note is-failed' : 'field-hint invite-note'} role="status">
        {note}
      </p>
    </section>
  )
}

/** 이니셜 동그라미에 넣을 글자: 닉네임의 첫 글자(영문은 대문자). 닉네임은 그 옆에 글자로 쓰므로 동그라미는 장식이다. */
function initialOf(nickname: string): string {
  return ([...nickname][0] ?? '').toUpperCase()
}

/**
 * 참가자 한 줄: 이니셜, 닉네임(최대 20자, 띄어쓰기 없이도 줄을 바꾼다), "나"·"방장" 칩, 오른쪽에 준비 상태 칩.
 * 준비 상태는 색과 함께 글자("준비 완료"/"준비 전")와 체크 표시로도 알린다. 이 줄은 live 영역이 아니다(상대의 준비는
 * 방 화면의 알림이 읽어 준다).
 */
function PlayerRow({ participant, isMe }: { participant: BattleParticipant; isMe: boolean }) {
  return (
    <li className="player-row">
      <span className="avatar avatar-lg" aria-hidden="true">
        {initialOf(participant.nickname)}
      </span>
      {/* {' '}: 칩 사이를 화면 읽기 프로그램이 띄어 읽게 둔다(flex 안이라 화면에는 빈칸이 생기지 않는다). */}
      <span className="player-id">
        <span className="player-name">{participant.nickname}</span>{' '}
        {isMe && <span className="chip chip-accent">나</span>}{' '}
        {participant.host && <span className="chip">방장</span>}
      </span>{' '}
      <span className={participant.ready ? 'chip chip-success player-ready' : 'chip chip-outline player-ready'}>
        {participant.ready && <IconCheck size={12} strokeWidth={2.4} />}
        {participant.ready ? '준비 완료' : '준비 전'}
      </span>
    </li>
  )
}

/** 이 대결의 규칙. 값은 서버 설정(app.battle.*, app.ai-hint.*)에서 온 rules를 쓴다. */
function RulesSummary({ rules }: { rules: BattleRules }) {
  const hintPenalties = rules.hintPenaltySeconds
    .slice(0, rules.hintCount)
    .map((seconds, index) => `${index + 1}단계 +${formatDuration(seconds)}`)
  if (rules.aiHintEnabled) {
    hintPenalties.push(`AI 힌트 +${formatDuration(rules.aiHintPenaltySeconds)}`)
  }
  return (
    <section className="card rules-card" aria-labelledby="rules-title">
      <h2 id="rules-title" className="section-title">
        규칙
      </h2>
      <ul className="rule-list">
        <li>
          둘 다 준비하면 {rules.countdownSeconds}초 뒤에 시작해서 {formatDuration(rules.durationSeconds)} 동안
          겨뤄요. 문제는 시작할 때 열려요.
        </li>
        <li>점수는 맞힐 때까지 걸린 시간에 벌점을 더한 값이고, 점수가 낮은 쪽이 이겨요. 같으면 먼저 맞힌 쪽이 이겨요.</li>
        <li>
          틀린 제출(틀렸습니다, 시간 초과, 메모리 초과, 런타임 에러)마다 벌점 +{formatDuration(rules.wrongPenaltySeconds)}.
          컴파일 에러와 채점 오류는 세지 않아요.
        </li>
        <li>
          {hintPenalties.length === 0
            ? '이 문제에는 힌트가 없어요.'
            : `힌트를 열면 벌점이 더해져요: ${hintPenalties.join(', ')}.`}
        </li>
        {/* 5단계의 AI 힌트. 코드가 이 컴퓨터 밖(Anthropic의 API)으로 나간다는 것을 시작하기 전에 알린다. */}
        {rules.aiHintEnabled && (
          <li>
            AI 힌트는 글 힌트를 모두 연 뒤에 한 번 받을 수 있어요. 편집기의 코드와 마지막 채점 결과를 AI(Claude)에게
            보내면, AI가 그 코드에서 짚을 곳을 하나 알려 줘요. 벌점은 답이 온 때 더해지고, 받지 못하면 없어요.
          </li>
        )}
        {/* 서버의 조기 종료(OPPONENT_CANNOT_WIN)다. 상대가 맞힌 뒤에 힌트를 열면 그 자리에서 질 수도 있어서 미리 알린다. */}
        <li>
          한 사람이 맞힌 뒤에 다른 사람이 지금 맞혀도 그 점수보다 낮아질 수 없게 되면, 시간이 남아도 바로 끝나고 맞힌
          사람이 이겨요.{' '}
          {hintPenalties.length === 0
            ? '시간이 흐르거나 틀린 제출로 벌점이 더해지면 그렇게 될 수 있어요.'
            : '시간이 흐르거나 틀린 제출, 힌트로 벌점이 더해지면 그렇게 될 수 있어요.'}{' '}
          다른 사람의 제출이 채점 중이면 그 결과를 기다려요.
        </li>
        <li>상대의 코드는 볼 수 없고, 제출했는지와 판정만 보여요.</li>
      </ul>
    </section>
  )
}
