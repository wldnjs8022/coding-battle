import { Client, type IMessage, TickerStrategy } from '@stomp/stompjs'
import type { BattleEvent } from '../api/types.ts'
import { expireAuth, getToken } from '../auth/authStore.ts'

// 대결 소식을 받는 WebSocket(STOMP) 연결. React를 모른다(useBattleRoom.ts가 쓴다).
//
// - 주소는 이 페이지와 같은 출처의 /ws다. 개발 서버(5173)가 api(8080)로 넘겨 준다(vite.config.ts의 proxy).
// - 브라우저는 WebSocket 핸드셰이크에 헤더를 붙일 수 없다. 그래서 로그인 토큰은 STOMP CONNECT 프레임의
//   Authorization 헤더로 보낸다. 서버는 여기서 토큰을 확인하고, 틀리면 ERROR 프레임을 보내고 연결을 끊는다.
// - 이 연결로는 받기만 한다. 준비, 제출, 힌트, 기권처럼 상태를 바꾸는 일은 모두 REST로 한다.
// - 연결이 끊기면 @stomp/stompjs가 RECONNECT_DELAY_MS 뒤에 다시 연결한다. (다시) 연결될 때마다 뷰를 먼저 받은 뒤에
//   구독한다(beforeSubscribe). 끊긴 동안 놓친 소식은 그 뷰에 들어 있다.

/** 끊긴 뒤 다시 연결해 보기 전에 쉬는 시간. 서버가 꺼져 있으면 이 간격으로 계속 시도한다. */
const RECONNECT_DELAY_MS = 3000

/**
 * 하트비트 간격. 서버(Spring의 simple broker)와 같은 10초다. 서버는 이 간격의 3배 동안 아무것도 받지 못하면 연결을
 * 끊고, 이 쪽은 2배 동안 받지 못하면 끊고 다시 연결한다.
 */
const HEARTBEAT_MS = 10_000

const EVENT_TYPES = new Set<string>([
  'PLAYER_JOINED',
  'PLAYER_READY',
  'BATTLE_STARTED',
  'OPPONENT_SUBMITTED',
  'HINT_USED',
  'SUBMISSION_RESULT',
  'BATTLE_FINISHED',
])

/**
 * - connecting: 처음 연결하는 중
 * - live: 연결했고 구독까지 마쳤다. 소식이 바로바로 온다.
 * - lost: 연결이 끊겼거나 되지 않았다. 다시 연결하는 중이다.
 */
export type ConnectionStatus = 'connecting' | 'live' | 'lost'

/** beforeSubscribe의 결과. subscribe는 구독, retry는 이 연결을 끊고 잠시 뒤 처음부터 다시, stop은 연결을 아예 닫는다. */
export type SubscribeDecision = 'subscribe' | 'retry' | 'stop'

export interface BattleSocketHandlers {
  /** (다시) 연결될 때마다 구독하기 전에 부른다. 여기서 뷰를 받아 오고, 구독할지 정한다. */
  beforeSubscribe: () => Promise<SubscribeDecision>
  /** 구독을 마친 뒤에 부른다. */
  afterSubscribe: () => void
  onEvent: (event: BattleEvent) => void
  onStatusChange: (status: ConnectionStatus) => void
  /** 서버가 ERROR 프레임으로 거절했다. 토큰이 아직 유효한지 REST로 확인해 볼 때 쓴다. */
  onRejected: () => void
}

/** 이 페이지와 같은 출처의 /ws 주소. https로 열었으면 wss다. */
function socketUrl(): string {
  const url = new URL('/ws', window.location.href)
  url.protocol = url.protocol === 'https:' ? 'wss:' : 'ws:'
  return url.href
}

/** 받은 본문을 대결 소식으로 읽는다. 모르는 모양이면 null */
function parseEvent(body: string): BattleEvent | null {
  let value: unknown
  try {
    value = JSON.parse(body)
  } catch {
    console.warn('대결 소식을 JSON으로 읽지 못했다.', body)
    return null
  }
  if (
    typeof value === 'object' &&
    value !== null &&
    'type' in value &&
    typeof value.type === 'string' &&
    EVENT_TYPES.has(value.type) &&
    'battleId' in value &&
    typeof value.battleId === 'number'
  ) {
    return value as BattleEvent
  }
  console.warn('모르는 대결 소식이다.', value)
  return null
}

/**
 * battleId 대결의 소식을 받기 시작한다. 돌려준 함수를 부르면 연결을 닫고 다시 연결하지 않는다.
 * 구독하는 곳은 둘이다. /topic/battles/{id}(이 대결의 모든 소식)와 /user/queue/submissions(내 제출의 채점 결과).
 */
export function openBattleSocket(battleId: number, handlers: BattleSocketHandlers): () => void {
  let closed = false
  // 연결될 때마다 1씩 는다. 뷰를 받는 사이에 연결이 끊기고 새로 연결됐는지 알아보는 데 쓴다.
  let connectionNumber = 0

  const client = new Client({
    brokerURL: socketUrl(),
    reconnectDelay: RECONNECT_DELAY_MS,
    heartbeatIncoming: HEARTBEAT_MS,
    heartbeatOutgoing: HEARTBEAT_MS,
    // 하트비트를 보내는 타이머를 Web Worker에서 돌린다. 탭 두 개로 혼자 대결하면 한 탭은 늘 뒤에 있는데, Chrome은
    // 오래(5분 넘게) 뒤에 있는 탭의 반복 타이머를 1분에 한 번까지 늦출 수 있다. 그러면 하트비트가 30초 넘게 끊기고,
    // 서버는 그때 연결을 닫는다. Worker 안의 타이머는 이렇게 늦추지 않는다.
    heartbeatStrategy: TickerStrategy.Worker,
    // 연결할 때마다(다시 연결할 때도) 부른다. 그사이 다시 로그인했을 수 있으니 매번 지금 토큰을 넣는다.
    beforeConnect: (stomp) => {
      const token = getToken()
      stomp.connectHeaders = token === null ? {} : { Authorization: `Bearer ${token}` }
    },
    onConnect: () => {
      connectionNumber += 1
      void subscribeAfterLoading(connectionNumber)
    },
    onWebSocketClose: () => {
      if (!closed) {
        handlers.onStatusChange('lost')
      }
    },
    onStompError: (frame) => {
      console.warn('STOMP 서버가 거절했다:', frame.headers.message ?? frame.body)
      // 토큰 시간이 지났으면 REST처럼 로그인 화면으로 보낸다. 그대로 두면 거절당하는 연결을 계속 다시 시도한다.
      if (getToken() === null) {
        expireAuth()
      } else {
        handlers.onRejected()
      }
    },
  })

  async function subscribeAfterLoading(current: number) {
    const decision = await handlers.beforeSubscribe()
    // 뷰를 받는 사이에 닫았거나 연결이 끊겼으면 이 연결에서 할 일은 끝이다. 다시 연결되면 처음부터 한다.
    if (closed || current !== connectionNumber || !client.connected) {
      return
    }
    if (decision === 'stop') {
      close()
      return
    }
    if (decision === 'retry') {
      // 연결을 끊으면 RECONNECT_DELAY_MS 뒤에 다시 연결하면서 뷰부터 다시 받는다.
      client.forceDisconnect()
      return
    }
    client.subscribe(`/topic/battles/${battleId}`, receive)
    client.subscribe('/user/queue/submissions', receive)
    handlers.onStatusChange('live')
    handlers.afterSubscribe()
  }

  function receive(message: IMessage) {
    const event = parseEvent(message.body)
    // 내 제출 결과 큐에는 다른 대결의 소식이 올 수도 있다(지난 대결에 낸 제출이 늦게 채점됐을 때).
    if (event !== null && event.battleId === battleId) {
      handlers.onEvent(event)
    }
  }

  function close() {
    if (closed) {
      return
    }
    closed = true
    void client.deactivate()
  }

  client.activate()
  return close
}
