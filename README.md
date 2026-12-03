# 코테 대결 (coding-battle)

노트북 한 대에서 혼자 돌려 보는 1:1 코딩 테스트 대결 서버다. 비동기 채점, 실시간 통신, 동시성을 직접 짜 보고 일부러 깨뜨려 보는 공부용 프로젝트다. 설계는 [설계 문서](https://claude.ai/artifact/DN5Fzo27KXoC3kuXpM8b6A)에 있다.

## 지금 상태: 4단계 끝

| 된 것 | 확인 방법 |
| --- | --- |
| 닉네임 로그인(JWT), 문제 목록·본문 API | `./gradlew :api:test` |
| 문제 5개: 괄호 짝 맞추기, 동전 최소 개수, 미로 탈출, 합이 K인 쌍, 구간 합 구하기 | `./gradlew :common:checkProblems` |
| 채점 엔진: 제출마다 Docker 컨테이너 하나. 5문제의 정답 풀이는 AC, 악성 코드는 의도한 판정 | `./gradlew :judge-core:test` (102개) |
| 연습 제출 API: 제출과 채점 요청을 한 트랜잭션에 저장(아웃박스)하고, 큐로 돌아온 채점 결과를 한 번만 반영. 다시 켤 때 끝나지 않은 제출의 채점 요청을 다시 보냄. 결과와 내 제출 목록 조회 | `./gradlew :api:test` (304개) |
| 채점 워커: RabbitMQ에서 채점 요청을 하나씩 받아 Docker로 채점하고, 결과를 보낸 것이 확인된 뒤에야 요청을 ack | `./gradlew :judge-worker:test` (28개) |
| 2단계 완성 조건: 채점 중에 워커를 `kill -9` 해도, 같은 결과를 두 번 보내도 결과가 한 번만 반영 | `./gradlew :api:test --tests '*RealWorkerEndToEndTest' --rerun` |
| 1:1 대결 API: 방 만들기(6자리 초대 코드), 초대 코드로 들어가기, 준비(둘 다 준비하면 5초 뒤 시작, 30분), 대결 제출, 힌트, 나가기(시작 전), 기권(대결 중). 제출한 순서대로 점수를 매기고(결과가 늦게 와도 점수는 같다), 둘 다 맞힘·따라잡을 수 없음·시간 종료·기권으로 끝냄. 1초마다 도는 스케줄러가 시간 종료와 조기 종료를 확인 | `./gradlew :api:test` (304개) |
| 실시간 소식: STOMP(WebSocket)로 들어옴, 준비, 시작, 제출과 판정, 힌트, 끝을 두 사람에게 알림. DB에 커밋한 뒤에만 보내고, 끝났다는 소식은 한 번만. 내 채점 결과의 자세한 내용은 나에게만 | `./gradlew :api:test --tests '*BattleStompTest'` |
| 3단계 완성 조건: 브라우저 탭 두 개(닉네임 두 개)로 한 판을 끝까지 | `./gradlew :api:test --tests '*BattleEndToEndTest' --rerun`, 손으로는 아래 "대결 (3단계)" |
| React 화면: 로그인, 문제 목록, 문제 보기, Java 코드 편집기(Monaco), 채점 결과, 내 제출, 채점 대기가 길면 워커를 확인하라는 안내 | `cd web && npm run build` |
| React 대결 화면: 로비(방 만들기, 초대 코드로 들어가기), 대결 방(대기, 카운트다운, 대결, 시간 끝, 결과, 닫힌 방). 서버 시계로 재는 남은 시간, 끊기면 다시 연결 | `cd web && npm run build` |
| 대결을 끝내는 세 방법: 비관적 락(기본값), 조건부 UPDATE, 낙관적 락(V6의 `battles.version`). 설정 `app.battle.finish-strategy`로 고른다 | `./gradlew :api:test` (304개) |
| 4단계 완성 조건: 같은 대결을 여러 곳이 한꺼번에 끝내려 해도(요청 100개를 한꺼번에 보내는 상황 다섯과 채점 결과 둘만 겹치는 상황 하나, 방법 셋) 종료 소식은 1번, 승자는 1명이고, 끝 상태가 같은 일을 하나씩 한 어떤 순서의 결과와 같고, 끝낼 때를 만든 채점 결과나 기권이 바로 끝냄 | `./gradlew :api:test --tests '*BattleFinishRaceTest' --rerun` |
| 동시성 실험: 세 방법과 테스트에만 있는 순진한 방법 셋을 상황 여섯에서 여러 판 돌려 견준 표. 결정은 [ADR 0001](docs/adr/0001-battle-finish-concurrency.md) | `./gradlew :api:concurrencyLab` |

## 준비물

| 도구 | 버전 | 메모 |
| --- | --- | --- |
| JDK | 21 | Homebrew `openjdk@21`. 터미널에서 쓰려면 아래처럼 `JAVA_HOME`을 잡는다 |
| Docker Desktop | | MySQL·RabbitMQ·Redis, Testcontainers, 워커가 제출을 채점하는 컨테이너가 쓴다 |
| Node | 22.12 이상 (24로 확인) | `web/` |

Homebrew의 `openjdk@21`은 PATH에 저절로 잡히지 않는다. 터미널에서 `./gradlew`를 쓰기 전에 실행한다(`~/.zshrc`에 넣어 두면 편하다).

```bash
export JAVA_HOME=$(brew --prefix openjdk@21)/libexec/openjdk.jdk/Contents/Home
```

IntelliJ에서는 Project SDK와 Gradle JVM을 21로 고르면 된다.

## 실행

프로젝트 루트에서 차례로 실행한다. 채점 이미지는 처음 한 번만 만들면 된다(`judge-images/java`를 고쳤을 때는 다시 만든다).

```bash
docker compose up -d
```

```bash
./gradlew :judge-core:buildJudgeImage
```

```bash
./gradlew :api:bootRun
```

두 번째 터미널에서 채점 워커를 켠다.

```bash
./gradlew :judge-worker:bootRun
```

세 번째 터미널에서 화면을 띄운다.

```bash
cd web && npm install && npm run dev
```

브라우저에서 http://localhost:5173 을 연다.

- api는 `127.0.0.1:8080`에서만 열린다. 시작할 때 `problems/` 폴더를 읽어 DB에 반영하고, 로그에 `Synced problems ... 5 unchanged`처럼 찍는다. 2단계까지 쓰던 DB로 처음 띄우면 Flyway V5가 대결 테이블과 힌트 열을 더하고, 힌트를 채우느라 한 번은 `5 updated`가 찍힌다.
- compose 포트도 모두 `127.0.0.1`에만 열린다. MySQL은 `battle`/`battle`, RabbitMQ 관리 화면은 http://localhost:15672 (`battle`/`battle`)이다.
- 로그인 정보는 탭마다 따로라서 탭 두 개에 서로 다른 닉네임으로 로그인할 수 있다. 대결은 이렇게 탭 두 개로 혼자 해 본다(아래 "대결 (3단계)").
- api는 `/ws`에서 WebSocket(STOMP)도 받는다. 화면은 Vite 개발 서버를 거쳐 같은 출처(localhost:5173)로 붙는다(`web/vite.config.ts`). 다른 출처의 페이지가 붙으려 하면 api가 핸드셰이크를 403으로 거절한다.
- 채점은 워커가 한다. 워커는 RabbitMQ의 `judge.request` 큐에서 채점 요청을 받아 Docker 컨테이너로 채점하고, 결과를 `judge.result` 큐로 보낸다. api는 그 결과를 받아 DB에 반영한다. api에는 Docker도 채점 이미지도 필요 없다.
- 워커를 켜지 않으면 제출은 "채점 대기 중"(PENDING)에 머문다. 에러가 아니라 채점 요청이 `judge.request`에서 차례를 기다리는 것이다(관리 화면에서 그 큐의 Ready가 는다). 10초가 지나면 화면에 워커를 확인해 보라는 안내가 뜬다. 나중에 워커를 켜면 쌓인 요청을 차례로 채점하고, 화면은 그동안에도 결과를 물어보고 있으므로 다시 제출하지 않아도 결과가 나온다.
- 채점 이미지가 없으면 워커가 시작할 때 로그에 WARN을 남기고, 그 워커가 받은 요청은 SYSTEM_ERROR가 된다. 이미지가 이 코드보다 옛것이면(runner의 프로토콜 버전이 다르면) SYSTEM_ERROR "채점 이미지가 이 채점기와 맞지 않아요"가 된다. 위의 `./gradlew :judge-core:buildJudgeImage`로 다시 만든다.
- 채점하는 도중에 api를 꺼도 채점은 워커에서 계속된다. 결과는 `judge.result`에 남아 있다가 api가 다시 뜨면 반영된다.
- api는 뜰 때마다 그 전에 들어와 아직 끝나지 않은 제출(PENDING, JUDGING)의 채점 요청을 다시 보낸다. 큐에서 메시지가 사라졌어도 api를 다시 켜면 그 제출이 채점되게 하려는 것이다(아래 "채점 요청이 가는 길"). 대신 요청이나 결과가 멀쩡히 큐에 남아 있던 제출도 다시 보내서 한 번 더 채점할 수 있다. 예를 들어 워커를 끈 채 api만 다시 켜면 같은 요청이 둘이 되고 그 제출은 두 번 채점되지만, 결과는 처음 반영한 것만 남는다. api 로그에는 `Re-sending judge requests of unfinished submissions: ...`가 찍힌다.
- 워커를 끄는 방법에 따라 하던 채점이 다르게 끝난다. 터미널의 Ctrl+C(`bootRun`이든 `java -jar`든)나 IntelliJ의 Stop은 끄는 신호가 채점 중인 docker 명령(`docker create`, `docker start`)에도 가서 채점이 바로 끊긴다. 워커는 결과를 보내지 않고 요청을 큐에 돌려놓은 뒤 꺼지고(배달 실패로 세지 않는다), 다른 워커나 다음에 뜬 워커가 처음부터 다시 채점한다. 끄기 시작한 뒤에 나온 SYSTEM_ERROR도 신호 때문일 수 있어서 보내지 않고 같은 식으로 돌려놓는다. 끄는 동안 끝난 다른 판정(AC, WA 등)은 그대로 보낸다. `kill <워커의 pid>`처럼 JVM에만 신호를 보내면 docker 명령은 신호를 받지 않아 채점이 이어진다. 워커는 채점 중인 요청이 끝나기를 30초까지 기다렸다가 결과를 보내고 꺼진다(이때도 SYSTEM_ERROR는 돌려놓는다. 30초를 넘기면 요청을 ack하지 않은 채 꺼져서 다음 워커가 다시 채점한다). `kill -9`는 아래 "직접 깨뜨려 보기"에서 해 본다.
- RabbitMQ가 꺼져 있어도 api는 뜨고 제출도 받는다. 채점 요청은 아웃박스에 쌓였다가 RabbitMQ가 다시 뜨면 나간다. 그동안 `/actuator/health`는 DOWN(503)이다.
- RabbitMQ의 큐와 메시지는 `rabbitmq-data` 볼륨에 남아서, `docker compose down` 뒤 `up -d`로 컨테이너를 새로 만들어도 그대로다. RabbitMQ는 데이터를 호스트 이름이 든 폴더(`rabbit@rabbitmq`)에 두는데, `docker-compose.yml`이 호스트 이름을 `rabbitmq`로 정해 두었기 때문이다. 정해 두지 않으면 새 컨테이너가 빈 노드로 시작해 큐의 메시지를 잃는다.
- DB를 지울 때는 RabbitMQ도 함께 비운다. 제출 번호가 1부터 다시 매겨져서, 큐에 남아 있던 옛 요청과 결과가 같은 번호의 새 제출에 반영될 수 있기 때문이다. `docker compose down -v`는 `mysql-data`와 `rabbitmq-data` 볼륨을 함께 지운다. DB만 지웠다면 api와 워커를 끈 채 관리 화면에서 `judge.`로 시작하는 큐 네 개를 모두 비운(Purge Messages) 뒤 다시 켠다.
- 코드 초안은 이 브라우저에 닉네임·문제별로, 대결의 코드는 닉네임·대결별로 저장된다.

### 설정

api는 `api/src/main/resources/application.yml`의 `app.outbox`에서 아웃박스 릴레이를 정한다.

| 설정 | 기본값 | 뜻 |
| --- | --- | --- |
| `relay-interval` | `500ms` | 앞 차례가 끝나고 이만큼 쉰 뒤 아직 보내지 않은 채점 요청을 다시 찾는다 |
| `batch-size` | `100` | 한 차례에 보내는 최대 요청 수 |
| `confirm-timeout` | `5s` | RabbitMQ가 받았다고 확인해 주기를 기다리는 시간. 넘기면 보내지 못한 것으로 치고 다음 차례에 다시 보낸다 |
| `connect-retry-delay` | `5s` | RabbitMQ에 연결하지 못했을 때 다시 해 보기 전에 쉬는 시간 |

대결 규칙은 같은 파일의 `app.battle`에서 정한다. 점수를 초 단위로 매기므로 시간과 벌점은 초 단위로 떨어지는 값만 쓸 수 있다(`1500ms` 같은 값이면 api가 뜨지 않는다).

| 설정 | 기본값 | 뜻 |
| --- | --- | --- |
| `countdown` | `5s` | 둘 다 준비한 뒤 대결이 시작될 때까지 세는 시간 |
| `duration` | `30m` | 대결 시간 |
| `wrong-penalty` | `5m` | 맞히기 전에 낸 틀린 제출(WA, TLE, MLE, RE) 하나마다 점수에 더하는 벌점 |
| `hint-penalties` | `[3m, 7m]` | 힌트 1단계와 2단계를 열 때 더하는 벌점. 꼭 두 개다 |
| `tick-interval` | `1s` | 진행 중인 대결을 훑어 시간 종료와 조기 종료를 확인하는 간격. 앞 차례가 끝나고 이만큼 쉰 뒤 다시 돈다 |
| `finish-strategy` | `PESSIMISTIC` | 대결을 끝내는 곳(채점 결과 반영, 위의 확인, 힌트를 연 뒤의 확인, 기권)을 지키는 방법. `PESSIMISTIC`(비관적 락), `CONDITIONAL`(조건부 UPDATE), `OPTIMISTIC`(낙관적 락) 중 하나다. 아래 "대결을 끝내는 세 방법 (4단계)" |
| `optimistic-max-attempts` | `5` | `OPTIMISTIC`이 한 번 확인할 때 쓰기를 해 보는 최대 횟수(1 이상). 충돌하면 쉬지 않고 바로 다시 읽어 다시 정한다. 다 쓰면 예외 없이 그만두고 다음 확인에 맡긴다. 기권이 다 쓰면 409(`BATTLE_BUSY`)로 답한다 |

`spring.task.scheduling.pool.size`(`2`)는 `@Scheduled` 작업(아웃박스 릴레이, 대결 확인)을 돌리는 스레드 수다. 기본값 1이면 릴레이가 RabbitMQ의 확인을 기다리며 스레드를 5초까지 쥐고 있는 동안 1초마다 돌아야 하는 대결 확인이 밀린다. WebSocket(STOMP) 프레임은 이 스레드가 아니라 따로 둔 스레드 풀에서 처리한다(아래 "스케줄러").

설정은 명령줄 인자로 바꿔 띄울 수 있다. 시간 종료를 손으로 해 보려면 대결 시간을 줄인다. 이미 시작한 대결의 종료 시각은 바뀌지 않고, 새로 시작하는 대결부터 적용된다.

```bash
./gradlew :api:bootRun --args='--app.battle.duration=1m'
```

끝내기 방법도 같은 식으로 바꿔 띄울 수 있다(예: `--args='--app.battle.finish-strategy=OPTIMISTIC'`). 화면과 API는 그대로이고 누가 이기는지를 정하는 규칙도 같다. 다른 것은 같은 대결에 요청이 몰릴 때 무엇이 무엇을 기다리는지다. 그 밖의 작은 차이(낙관적 락만 기권에 `BATTLE_BUSY`를 줄 수 있다, 따라잡을 수 없음이 시간이 흘러 막 맞았는데 확인이 아직 돌지 않은 1초 안쪽에 온 기권은 방법마다 다르게 끝난다)는 아래 "요청 (REST)"와 "대결을 끝내는 세 방법 (4단계)"에 있다.

워커는 `judge-worker/src/main/resources/application.yml`에서 정한다.

| 설정 | 기본값 | 뜻 |
| --- | --- | --- |
| `app.judge.docker-command` | `docker` | docker 실행 파일. IntelliJ처럼 PATH가 다른 곳에서 띄워 못 찾으면 절대 경로(예: `/usr/local/bin/docker`)로 바꾼다 |
| `app.judge.image` | `coding-battle/judge-java:1` | 채점 이미지 |
| `app.judge.shutdown-timeout` | `30s` | `kill <pid>`로 끌 때 채점 중인 요청을 기다려 주는 시간 |
| `spring.rabbitmq.listener.simple.concurrency` | `2` | 워커 하나가 동시에 채점하는 요청 수. 요청 하나가 컨테이너 하나를 띄운다. 워커를 여러 개 띄워도 된다 |

## 채점 요청이 가는 길 (아웃박스와 큐)

```
브라우저 ──POST──▶ api ──(아웃박스 릴레이)──▶ [judge.request] ──▶ judge-worker ──▶ Docker
브라우저 ◀──GET─── api ◀───────────────────── [judge.result] ◀──┘
```

1. api가 한 트랜잭션 안에서 제출(`submissions`, PENDING)과 채점 요청(`outbox_events`)을 함께 저장하고 202로 답한다. 둘은 함께 커밋되거나 함께 롤백되므로 "저장됐는데 채점 요청은 없는 제출"이 생기지 않는다. 트랜잭션 안에서 RabbitMQ로 바로 보내면 보낸 뒤에 커밋이 실패할 수 있고, 커밋한 뒤에 보내면 그 사이에 서버가 죽을 수 있어서 이렇게 한다.
2. api 안의 아웃박스 릴레이가 0.5초마다 아직 보내지 않은 행을 `judge.request`로 보낸다. RabbitMQ가 받았다고 확인해 준(publisher confirm) 행에만 `sent_at`을 적는다. 확인을 받고 `sent_at`을 적기 전에 api가 죽으면 같은 요청이 한 번 더 나간다. 잃어버리는 것보다 두 번 가는 쪽을 고른 것이고(at-least-once), 두 번째는 6번에서 걸러진다.
3. 워커가 요청을 하나씩 받는다(prefetch 1, 수동 ack). 워커는 DB에 접근하지 않는다. 요청에는 제출 번호, 문제 slug, 테스트셋 해시, 코드만 들어 있고, 테스트케이스는 워커가 같은 `problems/` 폴더에서 읽는다. 폴더의 해시가 요청과 다르면 채점하지 않고, 채점하는 동안 바뀌었으면 판정을 버린다(둘 다 SYSTEM_ERROR. `problems/README.md`).
4. 워커가 JUDGING을 보내고 Docker 컨테이너에서 채점한다. 처음 틀린 테스트에서 멈춘다.
5. 워커가 결과(DONE)를 `judge.result`로 보내고, RabbitMQ가 받았다고 확인한 뒤에야 요청을 ack한다. ack하기 전에 워커가 죽으면 RabbitMQ가 요청을 다시 배달한다.
6. api가 결과를 조건부 UPDATE로 반영한다. JUDGING은 `WHERE status = 'PENDING'`, DONE은 `WHERE status <> 'DONE'`일 때만 바꾼다. 바뀐 행이 0개면 중복이거나 늦게 온 소식이라 버린다. 그래서 두 소식의 순서가 바뀌어 오거나 같은 소식이 여러 번 와도 결과는 같다.
7. DONE이 1행을 바꿨을 때만 `SubmissionJudgedEvent`가 난다. 대결에서 낸 제출이면 대결의 심판(`battle.BattleReferee`)이 같은 트랜잭션 안에서 이 이벤트를 받아 점수를 다시 매기고 끝낼지 확인한다(아래 "대결 (3단계)"). 연습 제출이면 아무것도 하지 않는다.

대결 제출도 연습 제출과 똑같이 이 길(아웃박스, `judge.request`, 워커, `judge.result`)로 채점된다. 다른 점은 `submissions.battle_id`에 대결이 적혀 있다는 것뿐이다.

| 큐 | 보내는 쪽 → 받는 쪽 | 들어 있는 것 |
| --- | --- | --- |
| `judge.request` | api의 아웃박스 릴레이 → 워커 | 채점 요청 |
| `judge.result` | 워커 → api | 채점 소식(JUDGING, DONE) |
| `judge.request.dlq` | RabbitMQ → api | 세 번 배달해도 끝내지 못한 채점 요청. api가 그 제출을 SYSTEM_ERROR "채점을 여러 번 시도했지만 끝내지 못했어요. 다시 제출해 주세요."로 끝낸다 |
| `judge.result.dlq` | RabbitMQ → 사람 | api가 읽을 수 없거나 열한 번 받아도 반영하지 못한 채점 소식. 받는 쪽이 없으니 관리 화면에서 들여다본다. 결과를 받지 못한 제출은 api를 다시 켤 때 다시 채점된다(아래) |

- 네 큐는 모두 quorum queue다. 메시지를 디스크에 남기고, ack 없이 돌아온 횟수(`x-delivery-count`)를 세어 한도(`x-delivery-limit`)를 넘으면 DLQ로 옮긴다. `judge.request`의 한도는 2라서 처음 배달까지 세 번 실패하면 옮긴다.
- 두 DLQ는 한도를 -1(없음)로 둔다. 한도를 적지 않으면 RabbitMQ 4가 기본 한도 20을 두고 21번째 실패에서 메시지를 버리기 때문이다(DLQ에는 다시 옮길 곳이 없다). 그래서 `judge.request.dlq`를 받는 api가 DB에 쓰지 못해 계속 실패해도 요청이 사라지지 않고, DB가 돌아오면 그 제출을 끝낸다.
- 메시지는 모두 기본 교환기("")로 보내고, 큐 이름을 라우팅 키로 쓴다. 본문은 JSON이고 `content_type`은 `application/json`이다.
- api와 워커가 둘 다 같은 이름과 인자로 네 큐를 선언하므로 어느 쪽을 먼저 켜도 된다. 큐의 인자는 선언한 뒤에 바꿀 수 없다(인자가 다르면 RabbitMQ가 선언을 거절한다). `common`의 `JudgeQueues`에서 인자를 바꾸면 api와 워커를 모두 끄고, 관리 화면에서 `judge.request`와 `judge.result`가 비었는지 본 뒤 네 큐를 지우고 새 코드로 다시 켠다. 켜 둔 채 지우면 떠 있는 쪽이 1초 안에 옛 인자로 큐를 다시 만든다. 큐를 지우면 안에 있던 메시지도 사라지는데, 그래도 잃은 것이 있다면 api가 뜰 때 끝나지 않은 제출의 요청을 다시 보내므로(바로 아래) 그 제출은 채점된다.
- 큐에서 메시지가 사라지면 그 제출은 끝나지 않은 채 남는다. RabbitMQ의 데이터를 새로 만들었거나, 큐를 지웠거나, 결과가 `judge.result.dlq`로 간 경우다. 아웃박스는 그 요청을 이미 보냈다고 적어 두어서(`sent_at`) 다시 보내지 않는다. 그래서 api는 뜰 때 그 전에 들어와 아직 끝나지 않은 제출을 찾아, 채점 요청 행의 `sent_at`을 지워 릴레이가 다시 보내게 하고, 요청 행이 아예 없는 제출(1단계가 남긴 제출)에는 행을 새로 만든다(`UnfinishedSubmissionResender`). 1단계는 다시 켜질 때 이런 제출을 SYSTEM_ERROR로 끝냈지만, 코드가 DB에 남아 있으니 지금은 다시 채점한다. 요청이나 결과가 멀쩡히 큐에 남아 있던 제출도 다시 보내게 되지만, 결과는 6번의 조건부 UPDATE로 한 번만 반영되므로 같은 제출을 한 번 더 채점할 뿐이다. 잃는 것보다 두 번 보내는 쪽을 고른 것은 2번과 같다. api가 떠 있는 동안에는 돌지 않으므로, 메시지를 잃었으면 api를 다시 켠다.
- RabbitMQ 4는 `basic.nack(requeue=true)`로 돌려보낸 메시지는 세지 않는다(4.4.1에서 재 봤다). 그래서 워커는 실패한 요청을 `basic.reject(requeue=true)`로 돌려보내고(세어서 결국 DLQ로 간다), 끄는 신호에 끊긴 채점만 nack으로 돌려놓는다(요청의 잘못이 아니니 세지 않는다). 끄는 중에 나온 SYSTEM_ERROR도 신호 탓일 수 있어서 nack으로 돌려놓는다. 정말 오류라면 다음 워커가 같은 결과를 내서 보낸다.

## 대결 (3단계)

### 탭 두 개로 한 판 해 보기

api, 워커, 화면을 모두 켠다(위 "실행").

1. 탭 하나에서 닉네임 A로 로그인하고 머리글의 "대결"로 간다. 문제를 고르거나 "무작위로 고르기"로 두고 "방 만들기"를 누르면 6자리 초대 코드가 나온다.
2. 다른 탭에서 닉네임 B로 로그인하고 "대결"에서 그 코드를 넣어 들어간다(대소문자는 가리지 않는다). 첫 탭의 참가자 목록에 B가 바로 나타난다.
3. 두 탭에서 "준비"를 누른다. 둘 다 준비하면 5초 카운트다운 뒤에 문제와 편집기가 열리고 30분 타이머가 돈다.
4. 한 탭에서 틀린 답을 낸다. 그 탭의 결과 상자에는 판정, 실패한 테스트, 실행 시간이 나오고, 다른 탭의 상대 목록에는 판정만 나온다. 힌트를 열면 벌점을 먼저 묻고, 상대 쪽에는 "힌트 1개"만 보인다.
5. 4에서 틀린 답을 낸 탭에 정답 풀이(`problems/<slug>/solution/Main.java`)를 붙여 넣어 내면 그 탭은 맞힌 상태로 상대를 기다린다. 다른 탭도 맞히면 두 탭이 함께 결과 화면으로 바뀐다. 이긴 사람, 끝난 이유, 두 사람의 점수(분:초), 맞힌 때, 틀린 제출, 힌트가 나온다.
   - 벌점이 없는 탭이 먼저 맞히면 바로 끝난다. 상대는 지금 맞혀도 그 점수보다 낮아질 수 없기 때문이다(`OPPONENT_CANNOT_WIN`, 아래 "상태와 끝나는 이유").
   - 기다리는 데도 끝이 있다. 다른 탭이 지금 맞히면 받을 점수(흐른 시간 + 그 탭의 벌점)가 맞힌 탭의 점수에 닿을 때까지 맞히지 못하면 그때 같은 이유로 끝난다. 4에서 한 탭이 틀린 답과 힌트 1단계로 480초(300 + 180)를 받았다면 그 탭이 맞히고 8분쯤 뒤다.

- 한 사람은 끝나지 않은 대결에 하나만 들어갈 수 있다. 대결 탭을 닫았다면 로비에서 방을 만들거나 들어가려 할 때 나오는 "이미 참여 중인 대결이 있어요." 아래의 "참여 중인 대결로 가기"로 돌아간다.
- 대결에서 낸 제출은 연습 화면의 "내 제출"에 나오지 않는다. 섞이면 연습 화면이 채점 중인 대결 제출의 결과를 기다리느라 새 제출을 받지 않기 때문이다. 낸 사람은 GET /api/submissions/{id}로 대결 제출의 코드와 결과를 볼 수 있다.

### 규칙과 점수

- 문제 하나를 두고 30분 안에 점수가 낮은 쪽이 이긴다.
- 점수(초) = 정답을 낼 때까지 흐른 초(시작 시각부터, 초 아래는 버림) + 그 정답 앞에 낸 틀린 제출 수 × 300 + 정답을 내기 전에 연 힌트의 벌점(1단계 180, 2단계는 420 더).
- 시각은 채점이 끝난 때가 아니라 제출한 때다. 큐가 밀려 채점이 늦게 끝나도 불리하지 않다.
- 틀린 제출은 WA, TLE, MLE, RE다. CE와 SYSTEM_ERROR는 세지 않는다. 코드를 돌려 보지도 못했거나 채점기 쪽 문제라서다.
- 점수가 같으면 정답을 먼저 낸 쪽이 이긴다. 그 시각까지 같으면 비긴다.
- 맞힌 뒤에는 제출도 힌트도 받지 않는다. 정답을 내고 채점을 기다리는 동안 연 힌트는 그 정답의 점수에 들지 않는다.
- 예(손으로 해 본 판): A는 0:34에 WA, 1:13에 힌트 1단계, 1:38에 AC를 냈다. 98 + 300 + 180 = 578초(9:38)다. B는 0:56에 CE, 2:01에 AC를 냈다. 121초(2:01)다. 먼저 맞힌 것은 A지만 점수가 낮은 B가 이긴다(BOTH_SOLVED).

채점 결과는 순서가 뒤바뀌어 올 수 있다. 그래서 점수는 한 사람의 제출을 제출 순서대로 훑어 매긴다(`battle.BattleScoring`). 채점이 끝나지 않은 제출을 만나면 거기서 멈추고(그 제출이 정답일 수도 있다), 처음 만난 AC가 점수에 들어가며 그 뒤에 낸 제출은 세지 않는다. 먼저 낸 WA의 결과가 나중에 낸 AC보다 늦게 와도, 다 채점된 뒤의 점수는 같다.

### 상태와 끝나는 이유

```
WAITING ──둘 다 준비──▶ IN_PROGRESS ──시간 종료, 채점 중인 제출 있음──▶ FINISHING ──결과가 나옴──▶ FINISHED
   │                        └────────── 둘 다 맞힘, 따라잡을 수 없음, 시간 종료, 기권 ──────────▶ FINISHED
   └──시작 전에 나감──▶ CANCELLED
```

| 끝난 이유 | 언제 | 이기는 사람 |
| --- | --- | --- |
| `BOTH_SOLVED` | 둘 다 맞혔다. 맞힌 성적은 바뀌지 않으므로 바로 끝낸다. 시간이 끝난 뒤에 채점이 끝났어도 정답을 시간 안에 냈으면 이것이다 | 점수가 낮은 쪽. 같으면 정답을 먼저 낸 쪽, 그 시각까지 같으면 무승부 |
| `OPPONENT_CANNOT_WIN` | 시간이 남았고, 한 사람만 맞혔고, 상대에게 채점 중인 제출이 없고, 상대가 지금 맞혀도 받을 점수(지금까지 흐른 초 + 틀린 수 × 300 + 연 힌트의 벌점)가 맞힌 사람의 점수 이상이다 | 맞힌 사람 |
| `TIME_UP` | 끝나는 시각이 지났고 채점 중인 제출이 없다. 남아 있으면 FINISHING으로 바꾸고 결과를 기다린다 | 한 사람만 맞혔으면 그 사람, 아무도 못 맞혔으면 무승부 |
| `FORFEIT` | 진행 중(카운트다운 포함)에 끝나는 시각 전에 한 사람이 기권했다 | 상대 |
| `CANCELLED` | 시작 전에 한 사람이 나갔다(나가기). 상태도 CANCELLED가 된다 | 없음 |

- 상대에게 채점 중인 제출이 있으면 그것이 정답일 수 있으니 조기 종료하지 않고 기다린다. 1초마다 도는 스케줄러가 다시 확인한다.
- 끝나는 시각부터는 제출, 힌트, 기권을 받지 않는다(`BATTLE_OVER`). FINISHING일 때도, 스케줄러가 상태를 아직 바꾸지 않아 IN_PROGRESS로 남아 있을 때도 같다(아래 "요청 (REST)").
- 기권 등으로 이미 끝난 대결의 제출 결과가 늦게 오면, 낸 사람에게 결과는 알리지만 끝난 대결의 성적과 승자는 바꾸지 않는다.

### 요청 (REST)

대결 API는 모두 `/api/battles` 아래의 REST이고, 상태를 바꾸는 요청도 모두 여기로 온다. 다른 API처럼 로그인 토큰이 있어야 하고, 참가자가 아닌 사람에게는 대결이 있어도 404(`BATTLE_NOT_FOUND`)로 답한다. 대결을 바꾸는 요청은 대결 행을 잠근 뒤의 상태를 보고 받을지 정한다(아래 "여럿이 동시에 바꿀 때"). 기권만은 끝내기 방법(`app.battle.finish-strategy`)을 따른다. 기본값인 비관적 락은 똑같이 잠근 뒤에 정하고, 다른 두 방법은 잠그지 않고 읽어 정한 뒤 받을 조건(진행 중, 끝나는 시각 전)을 UPDATE의 WHERE로 한 번 더 확인한다(아래 "대결을 끝내는 세 방법 (4단계)"). 받을 조건은 어느 쪽이든 같다. 다만 낙관적 락만 다르게 답하는 경우가 둘 있다. 규칙대로라면 이미 끝났어야 할 대결(예: 따라잡을 수 없음이 시간이 흘러 막 맞았는데 1초마다 도는 확인이 아직 돌지 않았다)에 온 기권이면, 그 끝내기를 쓰고 커밋한 뒤 `BATTLE_OVER`로 답한다. 같은 대결의 다른 쓰기와 계속 부딪혀 정한 횟수를 다 쓰면 `BATTLE_BUSY`로 답한다.

| 요청 | 하는 일 | 409로 거절할 때 |
| --- | --- | --- |
| `POST /api/battles` | 방을 만든다(201). `problemSlug`가 없으면 문제를 무작위로 고른다 | 끝나지 않은 다른 대결에 들어가 있다(`ALREADY_IN_BATTLE`) |
| `POST /api/battles/join` | 초대 코드로 들어간다. 이미 그 방의 참가자면 아무것도 바꾸지 않고 화면만 준다 | WAITING이 아니다(`BATTLE_ALREADY_STARTED`, 닫힌 방도), 두 자리가 찼다(`BATTLE_FULL`), 끝나지 않은 다른 대결에 들어가 있다(`ALREADY_IN_BATTLE`) |
| `GET /api/battles/{id}` | 대결 화면 전체(뷰). 읽기만 한다 | |
| `POST /api/battles/{id}/ready` | 준비. 둘 다 준비하면 시작 시각(지금 + 5초)과 끝나는 시각을 정한다 | WAITING이 아니다(`BATTLE_ALREADY_STARTED`) |
| `POST /api/battles/{id}/submissions` | 대결 제출(202). 연습 제출과 같은 길로 채점한다 | 시작 시각 전(`BATTLE_NOT_STARTED`), 끝나는 시각부터와 끝났거나 닫힌 대결(`BATTLE_OVER`), 이미 맞혔다(`ALREADY_SOLVED`) |
| `POST /api/battles/{id}/hints` | 다음 단계의 힌트를 연다. 본문은 연 사람만 응답으로 받는다 | 제출과 같다. 더 열 힌트가 없다(`NO_MORE_HINTS`) |
| `POST /api/battles/{id}/leave` | 나가기. 시작 전(WAITING)의 방을 닫는다(CANCELLED). 이미 닫힌 방이면 아무것도 바꾸지 않고 화면만 준다 | 시작했다(`BATTLE_ALREADY_STARTED`, 카운트다운 중과 FINISHING도), 끝났다(`BATTLE_OVER`) |
| `POST /api/battles/{id}/forfeit` | 기권. 진행 중(카운트다운 포함)이면 끝내고 상대가 이긴다(FORFEIT) | 시작 전(`BATTLE_NOT_STARTED`), 끝나는 시각부터와 끝났거나 닫힌 대결(`BATTLE_OVER`. 낙관적 락은 규칙대로라면 이미 끝났어야 할 대결이면 그 기권이 그렇게 끝낸 뒤 이렇게 답한다). 끝내기 방법이 낙관적 락일 때만, 같은 대결의 다른 쓰기와 계속 부딪혀 정한 횟수를 다 썼다(`BATTLE_BUSY`) |

| 코드(409) | 화면에 나오는 문장 |
| --- | --- |
| `BATTLE_ALREADY_STARTED` | 이미 시작했거나 끝난 대결이에요. |
| `BATTLE_FULL` | 방이 가득 찼어요. |
| `ALREADY_IN_BATTLE` | 이미 참여 중인 대결이 있어요. 응답에 그 대결의 번호(`battleId`)가 함께 온다 |
| `BATTLE_NOT_STARTED` | 아직 대결이 시작되지 않았어요. |
| `BATTLE_OVER` | 대결이 끝났어요. |
| `ALREADY_SOLVED` | 이미 맞혔어요. |
| `NO_MORE_HINTS` | 더 열 힌트가 없어요. |
| `BATTLE_BUSY` | 다른 요청과 겹쳐서 처리하지 못했어요. 다시 시도해 주세요. 대결은 그대로라서 다시 누르면 된다(낙관적 락의 기권에서만 나온다) |

없는 대결(`BATTLE_NOT_FOUND`), 없는 문제(`PROBLEM_NOT_FOUND`), 맞는 방이 없는 초대 코드(`INVITE_CODE_NOT_FOUND`)는 404다. 에러 본문은 다른 API와 같은 모양(RFC 9457, `code`에 위의 이름)이고, 제출 본문의 검사(빈 코드, 64KB가 넘는 코드)도 연습 제출과 같다.

- 나가기와 기권은 다른 요청이다. 한 요청으로 받으면 서버는 잠근 뒤의 상태로 뜻을 정할 수밖에 없다(시작 전이면 방 닫기, 진행 중이면 기권). 그러면 내가 준비한 채 "나가기"를 누르고 묻는 창이 떠 있는 사이 상대가 준비해 대결이 시작됐을 때, 그 나가기가 기권으로 처리돼 시작한 줄도 모르는 대결에서 기권패가 남는다. 나가기는 WAITING일 때만 방을 닫고 이미 시작했거나 끝난 대결이면 409로 거절하므로, 화면은 뷰를 다시 받아 카운트다운을 보여 준다(`web/README.md`의 "대결 (3단계)"). 그만두려면 대결 화면에서 기권한다.
- 기권도 제출, 힌트처럼 끝나는 시각 전까지만 받는다. 끝나는 시각이 지나도 1초마다 도는 스케줄러가 상태를 바꿀 때까지는 IN_PROGRESS로 남는다. 이때 기권을 받는다면 같은 때 누른 기권이 스케줄러보다 먼저 잠금을 얻으면 FORFEIT, 늦으면 거절이 되어 결과가 스케줄러의 타이밍에 달린다. 그래서 끝나는 시각이 된 대결은 언제나 위의 끝나는 규칙대로 끝난다(채점 중인 제출이 있으면 FINISHING에서 기다린다).

### 실시간 소식 (WebSocket, STOMP)

- 상태를 바꾸는 요청(만들기, 들어가기, 준비, 나가기, 제출, 힌트, 기권)은 모두 REST다(위 "요청 (REST)"). WebSocket은 서버가 소식을 알리는 데만 쓰고, 브라우저가 보내는 메시지(STOMP SEND)는 거절한다. 막지 않으면 브라우저가 대결 토픽으로 가짜 종료 소식을 보내 상대에게 그대로 전해질 수 있다.
- 주소는 `/ws` 하나이고 SockJS 없는 순수 WebSocket이다. 브라우저는 핸드셰이크에 헤더를 붙일 수 없어서, 핸드셰이크는 토큰 없이 받고 STOMP CONNECT 프레임의 `Authorization: Bearer <JWT>`를 REST와 같은 JwtDecoder로 확인한다. 틀리면 ERROR 프레임을 보내고 연결을 닫는다.
- 구독할 수 있는 곳은 둘이다. `/topic/battles/{id}`는 그 대결의 참가자만, `/user/queue/submissions`는 로그인한 누구나 구독한다. 뒤쪽은 Spring이 그 사람의 연결만의 큐로 바꿔 주므로 남의 결과는 오지 않는다.
- 한 연결에서 받는 SUBSCRIBE는 8번까지다(화면은 연결마다 두 번 구독한다). 9번째에는 ERROR 프레임을 보내고 연결을 닫는다. 구독을 그만둬도(UNSUBSCRIBE) 수는 줄지 않고, 다시 연결하면 처음부터 센다. 막지 않으면 연결 하나가 같은 주소를 몇만 번 구독할 수 있다. 메모리 브로커는 한 연결의 같은 주소 구독이 하나 늘 때마다 그 구독 목록을 통째로 복사해서 비용이 구독 수의 제곱으로 늘고, 소식 하나도 구독 수만큼 나간다. 그동안 채점 결과를 반영하는 스레드나 다른 사람의 연결이 기다린다(`config.StompAuthorizationInterceptor`).
- 하트비트는 서로 10초다. 브로커는 api 안의 메모리 브로커라서 api를 두 대 띄우면 서로의 구독자에게 보낼 수 없다(설계 문서의 선택 단계인 Redis Pub/Sub 같은 바깥 중계가 필요하다).
- 화면은 (다시) 연결할 때마다 GET /api/battles/{id}로 화면 전체를 먼저 받고 구독한다. 소식은 받은 화면을 고칠 뿐이고 기준은 언제나 GET이다. 그래서 끊긴 동안 놓친 소식이 있어도 화면이 틀어지지 않는다(`web/README.md`의 "대결 (3단계)").

| 소식(`type`) | 받는 곳 | 언제 | 그 밖의 필드 |
| --- | --- | --- | --- |
| `PLAYER_JOINED` | `/topic/battles/{id}` | 상대가 들어왔다 | userId, nickname |
| `PLAYER_READY` | 같다 | 누가 준비했다 | userId |
| `BATTLE_STARTED` | 같다 | 둘 다 준비했다 | startsAt, endsAt, serverNow, problemSlug |
| `OPPONENT_SUBMITTED` | 같다 | 제출을 저장했을 때(PENDING) 한 번, 채점이 끝났을 때(DONE) 한 번 더. 낸 사람도 받는다 | userId, submissionId, submittedAt, status, verdict |
| `HINT_USED` | 같다 | 누가 힌트를 열었다. 힌트 본문은 연 사람만 응답으로 받는다 | userId, level |
| `SUBMISSION_RESULT` | `/user/queue/submissions` | 내 제출의 채점이 끝났다. 낸 사람에게만 간다 | submissionId, status, verdict, failedCase, timeMs, message |
| `BATTLE_FINISHED` | `/topic/battles/{id}` | 끝났다(FINISHED) 또는 방이 닫혔다(CANCELLED) | status, winnerUserId, finishReason, participants |

모든 소식에는 `type`과 `battleId`가 있고, JSON의 모양은 `web/src/api/types.ts`의 `BattleEvent`와 같다. 상대에게는 판정만 가고 코드, 실패한 테스트, 실행 시간, 설명은 가지 않는다. FINISHING으로 바뀔 때는 소식이 없다. 화면이 서버 시계로 끝나는 시각을 보고 스스로 "시간이 끝났어요"로 바꾼다.

### 여럿이 동시에 바꿀 때

같은 대결을 두 사람의 요청, 채점 결과, 스케줄러가 한꺼번에 바꾸려 할 수 있다(동시에 준비, 나가기와 상대의 준비가 겹침, 기권과 정답이 겹침, 시간 종료와 정답이 겹침). 대결을 바꾸는 트랜잭션은 같은 순서를 지킨다(`battle.BattleRepository`의 설명). 방 만들기, 들어가기, 준비, 제출, 힌트 적기, 나가기는 언제나 아래 순서다. 대결을 끝내는 쪽(채점 결과 반영, 스케줄러의 확인, 힌트를 연 뒤의 확인, 기권)은 기본값인 비관적 락(`app.battle.finish-strategy: PESSIMISTIC`)일 때 아래 순서이고, 다른 두 방법은 2·3번 대신 잠그지 않고 읽은 뒤 쓸 때만 행을 잡는다. 채점 결과는 쓸 것이 없어 보여도 잡는다(아래 "대결을 끝내는 세 방법 (4단계)"). 4·5번은 어느 방법이든 같다(4번의 끝내기 WHERE는 비관적 락의 것이다. 조건부 UPDATE는 읽은 상태 하나로만 잡고(`status = ?`), 낙관적 락은 `version = ?`을 더한다).

1. READ COMMITTED로 트랜잭션을 연다.
2. 맨 먼저 대결 행을 잠근다(`SELECT ... FOR UPDATE`). 같은 대결을 바꾸려는 다른 트랜잭션은 여기서 줄을 선다.
3. 잠근 뒤에 참가자와 제출을 읽는다. READ COMMITTED에서는 문장마다 그때까지 커밋된 것을 보므로 앞 사람이 커밋한 것을 모두 본다. MySQL의 기본값인 REPEATABLE READ에서는 처음 읽은 때의 스냅숏이 끝까지 보여서, 잠그기 전에 무엇이든 읽었다면 줄을 서는 사이 커밋된 결과를 놓친다. 그래서 채점 결과를 반영하는 `JudgeResultService`도 READ COMMITTED로 바꿨다. 대결 쪽이 그 트랜잭션 안에서 점수를 매기기 때문이다.
4. 상태를 바꾸는 UPDATE는 기대한 상태일 때만 바꾸는 조건부 UPDATE다(끝내기는 `... WHERE id = ? AND status IN ('IN_PROGRESS', 'FINISHING')`). 1행을 바꾼 트랜잭션만 소식을 보낸다. 그래서 끝났다는 소식은 한 번만 나가고 승자도 하나다.
5. 소식은 커밋된 뒤에 보낸다(`battle.BattleNotifier`의 트랜잭션 동기화). 롤백된 변경을 알리는 일은 없다. 커밋과 보내기 사이에 api가 죽으면 그 소식은 빠지지만 화면은 다시 연결할 때 GET으로 맞춘다. 채점 요청처럼 빠지면 안 되는 메시지는 아웃박스로 보내지만, 화면 알림은 다시 맞출 수 있어서 가볍게 보낸다.

- 나가기와 상대의 준비가 겹쳐도 이 잠금이 줄을 세운다. 나가려는 사람이 이미 준비해 둔 상태에서 상대의 준비가 먼저 잠그면 대결이 시작되고, 뒤의 나가기는 409(`BATTLE_ALREADY_STARTED`)를 받는다(나가려는 사람이 아직 준비하지 않았다면 상대의 준비만 적히고 방은 그대로 기다리므로, 뒤의 나가기가 방을 닫는다). 나가기가 먼저면 방이 닫히고 뒤의 준비가 같은 409를 받는다. 어느 쪽이든 나가려던 사람이 기권패를 하는 일은 없다(위 "요청 (REST)").
- 방 만들기와 들어가기는 사용자 행도 잠근다. "한 사람은 끝나지 않은 대결에 하나만" 규칙은 "있는지 읽고 없으면 넣는다"라서, 같은 사람의 요청 둘(만들기를 두 번 누름)이 동시에 읽으면 둘 다 넣을 수 있기 때문이다.
- 채점 결과를 반영하는 트랜잭션 안에서 대결 쪽은 예상한 상태(연습 제출, 이미 끝난 대결, 없는 대결)에서 예외를 던지지 않고 돌아간다. 예외를 던지면 결과까지 롤백되고 같은 이유로 매번 실패해서, 열한 번째에 `judge.result.dlq`로 가고 그 제출은 채점 중으로 남는다(2단계에서 배운 것).

### 스케줄러

- `battle.BattleTicker`가 1초마다(앞 차례가 끝나고 1초 쉰 뒤) 진행 중(IN_PROGRESS, FINISHING)인 대결을 훑는다. 대결마다 따로 트랜잭션을 열고 확인한다. 기본값인 비관적 락은 그 대결의 행을 잠근 뒤 확인하고, 다른 두 끝내기 방법은 잠그지 않고 읽어 쓸 것이 있을 때만 행을 잡는다(아래 "대결을 끝내는 세 방법 (4단계)"). 시간이 흘러서만 맞는 조건(시간 종료, 따라잡을 수 없음)은 아무 요청이 없어도 여기서 잡힌다. 채점 결과를 반영할 때와 힌트를 열 때도 같은 확인을 바로 한다. 둘 다 맞히면 스케줄러를 기다리지 않고 끝난다.
- 스케줄러 스레드는 둘이다(`spring.task.scheduling.pool.size: 2`). 아웃박스 릴레이가 RabbitMQ의 확인을 기다리며 한 스레드를 몇 초 쥐고 있어도 대결 확인이 밀리지 않는다. WebSocket(STOMP)의 프레임은 이 두 스레드가 아니라 `config.WebSocketConfig`가 채널마다 따로 준 스레드 풀에서 처리한다. 브라우저에서 오는 프레임은 `clientInboundChannel-…`, 브라우저로 가는 프레임은 `clientOutboundChannel-…` 스레드이고, 풀마다 CPU 수의 2배까지 둔다(아래 함정 둘).
- 함정 하나. Spring Boot는 TaskScheduler 빈이 하나라도 있으면 자기 스케줄러(`taskScheduler`)를 만들지 않는데, WebSocket 설정(`@EnableWebSocketMessageBroker`)이 하트비트용 TaskScheduler를 만든다. 그대로 두면 `@Scheduled`가 브로커의 스케줄러에서 돌고 `pool.size`는 아무 데도 쓰이지 않는다. 그래서 `config.SchedulingConfig`가 Boot의 빌더로 `taskScheduler`를 직접 만든다. api 로그에서 대결 확인의 스레드 이름이 `scheduling-1`, `scheduling-2`면 제대로 된 것이고, `MessageBroker-…`면 브로커의 스케줄러에서 도는 것이다(예: `[   scheduling-1] c.codingbattle.api.battle.BattleReferee  : Battle 4 is out of time; waiting for the submissions still being judged`).
- 함정 둘. 이렇게 만든 `taskScheduler`는 AsyncTaskExecutor이기도 하다. Boot의 WebSocket 설정은 AsyncTaskExecutor 빈이 하나뿐이면 그것을 STOMP의 두 채널(브라우저에서 오는 프레임, 브라우저로 가는 프레임)의 스레드로 쓴다. 그대로 두면 모든 연결의 프레임(CONNECT, SUBSCRIBE, 하트비트, 소식)이 대결 확인, 아웃박스 릴레이와 두 스레드를 나눠 쓴다. 그러면 프레임이 몰릴 때 시간 종료가 늦어지고, 릴레이가 RabbitMQ의 확인을 기다리는 동안에는 남은 한 스레드가 모든 연결의 프레임까지 맡는다. 그래서 `config.WebSocketConfig`가 두 채널에 따로 스레드 풀을 준다. `registration.executor(...)`로 줘야 한다. Boot도 같은 메서드로 정하는데 우리 설정이 그 뒤에 불려서 이긴다. `taskExecutor()`로 주면 Boot가 정한 것에 진다. `config.SchedulingConfigTest`가 두 함정을 모두 확인한다.
- 대결 코드의 "지금"은 모두 `java.time.Clock` 빈에서 읽는다(`battle.BattleClock`). 테스트는 이 빈을 손으로 돌리는 시계(`TestClock`)로 바꿔 30분을 기다리지 않고 시간 종료를 확인한다.

### 데이터

- Flyway V5가 `battles`, `battle_participants`를 만들고 `submissions.battle_id`, `problems.hint1_md`·`hint2_md`를 더한다. 열마다 뜻은 `V5__create_battles.sql`의 주석에 있다.
- 참가자의 성적(틀린 수, 맞힌 시각, 정답 제출, 점수)은 제출에서 계산해 저장해 둔다. 힌트는 몇 개 열었는지 대신 연 시각을 남긴다. "정답을 내기 전에 연 힌트만 벌점"을 가리려면 시각이 필요하다.
- 힌트 본문은 api가 뜰 때 문제 폴더의 `hints.md`에서 앞의 두 개를 DB로 옮겨 둔다(제목, 본문과 같은 방법). 문제 화면(GET /api/problems/{slug})에는 나오지 않고 대결에서 연 사람만 받는다.

## 대결을 끝내는 세 방법 (4단계)

대결을 끝내는 곳(채점 결과 반영, 1초마다 도는 확인, 힌트를 연 뒤의 확인, 기권)이 같은 대결을 한꺼번에 끝내려 할 때, 그 판단을 지키는 방법 셋을 나란히 두고 쟀다. 셋 다 마지막 쓰기는 3단계의 조건부 UPDATE라서 종료 소식은 한 번, 승자는 하나다. 다른 것은 그 UPDATE 앞의 판단(누가 이기는지, 아직 기다려야 하는지)을 지키는 법이다.

| `app.battle.finish-strategy` | 방법 | 판단을 지키는 법 |
| --- | --- | --- |
| `PESSIMISTIC` (기본값) | 비관적 락 | 대결 행을 먼저 잠그고(`SELECT ... FOR UPDATE`) 읽고 정한다. 3단계 그대로다 |
| `CONDITIONAL` | 조건부 UPDATE | 잠그지 않고 읽어 정하고, 쓸 것이 있으면 그 상태 변화의 조건부 UPDATE로 행을 잡은 뒤 다시 읽어 확인한다. 다르면 커밋하기 전에 고쳐 쓴다. 끝내기는 읽은 상태 그대로일 때만 잡는다. 채점 결과는 쓸 것이 없어 보여도 잡는다 |
| `OPTIMISTIC` | 낙관적 락 | Flyway V6이 더한 `battles.version`과 함께 읽어 정하고, version이 그대로일 때만 쓴다. 채점 결과는 쓸 것이 없어 보여도 version을 쓴다. 0행이면 쉬지 않고 바로 다시 읽어 다시 정한다 |

- 방 만들기, 들어가기, 준비, 제출, 힌트 적기, 나가기는 어느 방법이든 3단계처럼 대결 행을 먼저 잠근다. 제출이 대결 행을 잠근 채 들어오므로, 잠그지 않는 두 방법도 마감 직전에 받은 제출을 놓치지 않는다. 조건부 UPDATE는 행을 잡은 뒤 다시 읽어서, 낙관적 락은 제출이 올린 version으로 알아챈다.
- 채점 결과의 트랜잭션은 쓸 것이 없어 보여도 커밋하기 전에 대결 행을 쥔다. 비관적 락은 먼저 잠그고, 조건부 UPDATE는 version만 올리는 UPDATE(`touch`)로 잡고, 낙관적 락은 version을 비교해 쓴다. 같은 대결의 결과 둘이 같은 때 와도 뒤의 것이 앞의 것의 커밋을 기다렸다가 둘 다 보고 끝내게 하려는 것이다. 처음 구현의 두 방법은 쓸 것이 없으면 잡지 않아서, 결과 둘이 서로를 채점 중으로 본 채 커밋하면 아무도 끝내지 않았고 그 틈의 기권이 낡은 성적으로 대결을 굳혔다(쓰기 치우침, ADR 0001의 "처음 구현에서 고친 것").
- 낙관적 락을 위해 대결에 딸린 것을 바꾸는 쓰기는 모두 같은 트랜잭션에서 version을 올린다(`battle.BattleRepository`의 버전 규칙). 기본값인 비관적 락에는 필요 없지만, 테스트가 한 Spring 컨텍스트 안에서 방법을 바꿔 가며 돌기 때문에 늘 지킨다.
- 따라잡을 수 없음이 시간이 흘러 막 맞았는데 1초마다 도는 확인이 아직 돌지 않은 틈(1초 안쪽)에 기권이 오면 방법마다 끝이 다르다. 비관적 락과 조건부 UPDATE는 기권을 받는다(FORFEIT). 낙관적 락은 규칙대로 끝내고(OPPONENT_CANNOT_WIN) 그 끝내기를 커밋한 뒤 기권을 409(`BATTLE_OVER`)로 거절한다. 둘 다 같은 일을 하나씩 한 어떤 순서의 결과다. 진 사람이 기권하면 이기는 사람은 같다. 규칙으로 이기는 사람이 기권하면 앞의 둘은 상대가 이기고, 낙관적 락은 기권한 사람이 그대로 이긴다. 이 틈에서는 방법이 승자를 가른다.
- 방법은 위 "설정"의 `finish-strategy`로 고른다. 바꿔 띄우려면 `./gradlew :api:bootRun --args='--app.battle.finish-strategy=CONDITIONAL'`처럼 한다.

### 동시성 실험

```bash
./gradlew :api:concurrencyLab
```

세 방법과 테스트에만 있는 순진한 방법 셋(확인 단계를 뺀 조건부 UPDATE, 제출이 version을 올리지 않는 낙관적 락, 채점 결과가 바꿀 것이 없어 보이면 대결 행을 잡지 않는 조건부 UPDATE)을 상황 여섯에서 돌려 표를 남긴다. 상황은 S1 동시 정답, S2 정답과 시간 종료 겹침, S3 FINISHING 처리, S4 혼합(두 사람의 기권, 정답, 확인), S5 마감 직전 제출(여기까지 판마다 요청 100개), S6 결과 둘이 겹침(확인도 기권도 없이 채점 결과 둘만)이다. 끝 상태는 같은 일을 하나씩 한 모든 순서의 결과(`SerialOracle`)와 견주고, 틀린 판, 종료 소식 중복, 누가 끝냈나(채점 결과, 기권, 확인), 판과 요청의 시간, InnoDB 행 잠금 대기, 데드락, 연결 풀 대기, 방법마다의 충돌과 고쳐 쓰기를 센다.

- 결과는 `api/build/reports/concurrency-lab/results.md`(표와 틀린 판의 예)와 `rounds.csv`(판마다의 값)에 남는다. 다 돌면 터미널에 그 경로가 찍힌다.
- 칸(방법 × 상황)마다 21판이 기본이고 2분쯤 걸린다(실험 1분 41초, Gradle을 띄우는 시간까지 1분 56초). `-Plab.rounds=99`처럼 늘린다(99판이면 실험 7분 14초, 모두 7분 30초쯤). 경우는 판 번호를 3으로 나눈 나머지로 고른다. S1~S3과 S6은 경우가 셋, S4와 S5는 둘(첫 경우가 두 배로 돈다)이라 판 수는 3의 배수가 좋다.
- `./gradlew build`에는 들지 않는다. 몇 분 걸리고, 맞는지 확인하는 테스트가 아니라 재는 실험이라서다. 같은 판으로 맞는지 확인하는 것은 완성 조건 `BattleFinishRaceTest`가 빌드마다 한다.
- 1초마다 도는 스케줄러를 멈추고 잰다. 세 방법 중 하나라도 틀린 판이 있으면 표를 남긴 뒤 실패한다. 순진한 방법이 틀린 판은 세기만 한다.

칸마다 99판으로 잰 결과다(노트북 한 대, Testcontainers의 MySQL 8.4, 연결 풀 10개). 표는 99판 세 번 중 가장 가운데에 가까운 99c이고, 표 전체와 분석은 ADR에 있다. 처음 구현으로 잰 첫 결과는 교차 검토 뒤 고친 코드로 다시 잰 이 결과로 바꿨다(ADR의 "처음 구현에서 고친 것").

- 세 방법은 한 판도 틀리지 않았다(고친 코드로 네 번 잰 것을 모두 합치면 방법마다 1,908판). 모든 판을 끝낼 때를 만든 채점 결과나 기권이 바로 끝냈고, 확인이 끝낸 판은 없었다. 확인 단계를 뺀 조건부 UPDATE와 제출이 version을 올리지 않는 낙관적 락은 마감 직전 제출(S5)에서 매번 틀렸고, 앞의 것은 혼합(S4)에서도 67% 틀렸다. 시간 안에 받은 제출을 무시한 TIME_UP이 커밋되거나, 종료 소식과 DB의 성적이 달라졌다. 예외도 데드락도 없이 조용히 틀렸다.
- 채점 결과가 바꿀 것이 없으면 행을 잡지 않는 조건부 UPDATE(처음 구현)는 결과 둘만 겹친 S6에서 318판 중 310판을 끝내지 못하고 다음 확인에 넘겼다. 세 방법은 0판이었다. 그 틈의 기권이 낡은 성적으로 대결을 굳히는 것은 래치로 순서를 정한 테스트가 매번 보인다.
- 비관적 락은 판마다 요청 92~99개가 대결 행 앞에 줄을 섰다. 요청 p95가 34.3~59.4ms로 조건부 UPDATE(24.0~36.0ms)의 1.2~1.8배였고, S1~S5 모두 셋 중 가장 느렸다. 그래도 요청 100개가 같은 순간에 몰린 판이 p50 34~59ms에 끝났다.
- 조건부 UPDATE는 S1~S5 모두에서 비관적 락보다 빨랐다(요청 p95가 19~45% 짧았다). 낙관적 락은 충돌한 뒤 쉬지 않게 고치자 조건부 UPDATE와 비슷해졌다. 처음 구현은 충돌한 쪽이 대결 행을 쥔 채 쉬어서 S2와 S5에서 조건부 UPDATE보다 느렸다. MySQL은 다른 트랜잭션의 잠금을 기다렸다가 0행이 된 UPDATE의 잠금을 READ COMMITTED에서도 트랜잭션이 끝날 때까지 쥐기 때문이다(8.4.13에서 쟀다).

결정: 기본값은 비관적 락으로 둔다. 셋 다 맞았고, 비관적 락이 느린 것은 한 대결에 요청 100개가 같은 순간에 몰릴 때 요청 p95로 7~23ms다. 1:1 대결에서 한 대결을 동시에 바꾸는 쪽은 몇 개뿐이다. 다른 두 방법은 지켜야 할 것(조건부 UPDATE의 확인 단계, 모든 쓰기의 version 올리기, 채점 결과의 행 잡기)이 끝내는 코드 밖으로 번지고, 빠뜨리면 순진한 방법처럼 조용히 틀린다. 처음 구현도 그중 하나(채점 결과의 행 잡기)를 빠뜨렸다. 근거와 "다시 볼 때"는 [ADR 0001](docs/adr/0001-battle-finish-concurrency.md)에 있다.

## 직접 깨뜨려 보기

api, 워커, 화면을 모두 켠 채로 해 본다. 관리 화면은 http://localhost:15672 (`battle`/`battle`)의 Queues and Streams 탭이다.

- **채점 중에 워커를 `kill -9` 하기.** pair-sum에 정답 풀이(`problems/pair-sum/solution/Main.java`)를 붙여 넣고, `main` 맨 앞에 `Thread.sleep(800);`을 넣어(`throws` 뒤에 `InterruptedException`도 더한다) 제출한다. 답은 맞지만 채점이 15초쯤 걸린다. "채점 중"이 되면 `kill -9 $(pgrep -f JudgeWorkerApplication)`으로 워커를 죽인다. 제출은 "채점 중"에 머물고, 관리 화면의 `judge.request`는 Unacked 1이 Ready 1로 바뀐다. 워커를 다시 켜면 로그에 `took a judge request for 'pair-sum' (redelivered=true, x-delivery-count=1, ...)`이 찍히고(2가 나오기도 한다. 아래 참고), 처음부터 다시 채점한 결과가 한 번만 반영된다. 죽은 워커가 띄운 채점 컨테이너는 혼자 남아 채점을 마저 하고 저절로 지워진다(`docker ps --filter name=judge-`). 다시 켠 워커가 채점하는 컨테이너도 함께 보일 수 있으니 `docker rm -f`로 정리하지 않는다. 채점 중인 컨테이너를 지우면 맞는 코드도 MLE로 기록될 수 있다(`judge-images/java/README.md`의 "직접 확인하기").
  - 워커는 consumer 둘(concurrency 2)이 연결 하나를 같이 쓴다. 그 연결이 끊기면 RabbitMQ가 돌려받은 요청을 아직 끊긴 줄 모르는 다른 consumer에게 한 번 더 줬다가 다시 돌려받기도 해서, `kill -9` 한 번에 `x-delivery-count`가 2가 되기도 한다. 그러니 같은 제출을 다시 채점하는 동안 워커를 또 죽이면 배달 한도를 넘어 SYSTEM_ERROR로 끝날 수 있다.
  - 관리 화면에서 `judge.request`의 메시지를 Get messages로 들여다볼 때는 Ack mode를 기본값(Nack message requeue true)으로 둔다. 이렇게 보면 세지 않는다. Reject requeue true를 고르면 한 번 볼 때마다 배달 실패 하나로 세서, 세 번 들여다보면 그 요청은 DLQ로 간다.
- **Ready와 Unacked 보기.** 워커를 끈 채 문제를 바꿔 가며 몇 번 제출하면(한 문제 화면에서는 결과를 기다리는 동안 제출 버튼이 눌리지 않는다) `judge.request`의 Ready가 쌓인다. 워커를 켜면 채점하는 동안 Unacked가 되고(워커 하나에 둘까지), ack하면 사라진다. quorum queue는 이 숫자를 5초마다 모아서 보여 주므로 화면의 숫자는 몇 초 늦다.
- **같은 결과를 손으로 한 번 더 보내기.** api 로그의 `Judged submission 21: AC`(또는 워커 로그의 `Submission 21: judged AC`)에서 채점이 끝난 제출의 번호를 보고(화면에는 번호가 나오지 않는다), 관리 화면에서 `judge.result` 큐를 열어 Publish message에 Properties `content_type` = `application/json`을 넣고 Payload에 다른 결과를 적어 보낸다.

  ```json
  {"submissionId": 21, "status": "DONE", "verdict": "WA", "failedCase": "03", "timeMs": 5, "message": "손으로 보낸 결과"}
  ```

  api 로그에 `Submission 21 is already done (or does not exist); dropping a duplicate or late WA result`가 찍히고 화면의 결과는 그대로다. `content_type`을 `text/plain`처럼 JSON이 아닌 값으로 넣으면 api가 본문을 읽지 못하고 거절해서 메시지가 `judge.result.dlq`로 간다. `content_type`을 아예 빼면 Spring AMQP가 JSON으로 여기고 읽으므로 넣었을 때와 똑같이 처리된다. 워커를 끈 채 PENDING인 제출에 보내면 그 결과가 먼저 반영되고, 나중에 워커가 보낸 진짜 결과가 버려진다.
- **RabbitMQ를 끄고 제출하기.** `docker compose stop rabbitmq` 뒤에 제출해도 202가 온다. api 로그에 `Sent 0 of 1 outbox event(s); the rest stay unsent and are retried`가 한 번 찍히고, 채점 요청은 `sent_at`이 빈 채로 아웃박스에 남는다.

  ```bash
  docker compose exec mysql mysql -ubattle -pbattle battle -e "SELECT id, aggregate_id, created_at, sent_at FROM outbox_events ORDER BY id DESC LIMIT 5"
  ```

  `docker compose start rabbitmq`로 다시 켜면 10초쯤 뒤 `Outbox relay is sending again: sent 1 event(s)`가 찍히고, `sent_at`이 채워지고, 워커가 채점해 화면에 결과가 나온다.
- **요청을 잃고 api를 다시 켜기.** 워커를 끈 채 제출하고, 관리 화면에서 `judge.request`를 열어 Purge Messages로 비운다. 요청이 사라졌으니 워커를 켜도 제출은 "채점 대기 중"에 머문다. api를 다시 켜면 로그에 `Re-sending judge requests of unfinished submissions: 1 sent request(s) marked unsent again, 0 missing request(s) added`처럼 찍히고, 다시 보낸 요청을 워커가 채점한다(api가 꺼진 동안 화면이 결과를 물어보다 멈췄으면 "결과 다시 확인"을 누른다). 비우지 않은 채 워커를 끄고 api만 다시 켜면 같은 요청이 하나 더 들어가 Ready가 2가 된다. 워커를 켜면 두 번 채점하고, 두 번째 결과는 api 로그에 `already done`이 찍히며 버려진다.

### 대결에서

탭 두 개로 대결을 하면서 해 본다(위 "탭 두 개로 한 판 해 보기"). 대결 상태는 DB에서도 볼 수 있다.

```bash
docker compose exec mysql mysql -ubattle -pbattle battle -e "SELECT id, status, starts_at, ends_at, winner_user_id, finish_reason FROM battles ORDER BY id DESC LIMIT 5"
```

- **기권과 나가기.** 대결 중에 한 탭에서 "기권"을 누르면 두 탭이 바로 결과 화면이 된다. 상대가 못 맞혔어도 이긴다(FORFEIT). 시작하기 전에 "나가기"를 누르면 두 탭 모두 "방이 닫혔어요."가 된다(CANCELLED). 끝난 방이나 닫힌 방은 "한 사람에 하나"인 대결에 들지 않아서 바로 새 방을 만들 수 있다.
- **준비한 뒤의 나가기와 상대의 준비가 겹칠 때.** 한 탭에서 "준비"를 누른 뒤 "나가기"를 누른다. 묻는 창("… 그사이 상대가 준비해 대결이 시작되면 나가지 않고 대결을 시작해요. 나갈까요?")을 띄워 둔 채 다른 탭으로 가서 "준비"를 누르면 대결이 시작된다. 첫 탭으로 돌아와 확인을 누르면 나가기가 409(`BATTLE_ALREADY_STARTED`)로 거절되고, 첫 탭도 뷰를 다시 받아 카운트다운(이미 시작 시각이 지났으면 대결 화면)으로 바뀐다. DB의 상태는 `IN_PROGRESS` 그대로이고 기권패는 남지 않는다. 묻는 창이 떠 있는 동안에는 그 탭이 시작 소식을 화면에 반영하지 못해서, 확인을 누르는 순간 화면은 아직 대기실이다(위 "요청 (REST)").
- **시간 종료(TIME_UP).** 대결 시간을 1분으로 줄여 api를 띄운다(`./gradlew :api:bootRun --args='--app.battle.duration=1m'`). 아무도 못 맞히면 시간이 다 됐을 때 비긴다. 한 사람이 WA를 하나 낸 뒤에 맞히면 그 점수가 5분을 넘어서, 벌점이 없는 상대는 남은 1분 안에 맞히기만 하면 이긴다. 그래서 시간 종료까지 가고, 상대가 끝내 못 맞히면 맞힌 사람이 이긴다(TIME_UP). 벌점 없이 맞히면 상대가 지금 맞혀도 그 점수 이상이라, 상대에게 채점 중인 제출이 없는 한 바로 끝난다(OPPONENT_CANNOT_WIN).
- **시간이 끝날 때 워커를 꺼 두기(FINISHING).** 1분짜리 대결에서 워커를 끄고 끝나기 전에 한 탭에서 제출한다. 그 제출은 "채점 대기 중"에 머문다. 끝나는 시각이 지나면 두 탭에 "시간이 끝났어요."와 "채점 중인 제출의 결과를 기다리고 있어요."가 뜨고, api 로그에 `Battle 4 is out of time; waiting for the submissions still being judged`처럼 찍히고, DB의 상태는 `FINISHING`이다. 워커를 다시 켜면 그 제출이 채점되고 그 결과로 끝난다. 정답이었고 상대도 맞혔으면 시간 안에 낸 정답이라 BOTH_SOLVED, 아니면 TIME_UP이다.
- **두 사람이 동시에 준비.** 두 탭에서 거의 같은 때 "준비"를 눌러도 카운트다운은 한 번만 시작한다. 대결 행의 잠금이 둘을 줄 세워서, 먼저 잠근 쪽은 상대가 아직 준비하지 않은 것을 보고 그냥 커밋하고, 뒤의 쪽은 그 커밋을 본 뒤 시작하기 때문이다. 잠금을 빼면 어떻게 되는지는 테스트로 본다. `BattleService.ready`의 `lockAsParticipant(battleId, userId)`를 잠그지 않는 읽기(`repository.find`와 `findParticipants`)로 바꾸고 `./gradlew :api:test --tests '*BattleConcurrencyTest.readyPressedByBothAtTheSameMomentStartsTheBattleOnce'`를 돌리면, 두 트랜잭션이 서로의 준비를 못 본 채 커밋해서 둘 다 준비했는데 시작하지 않는 판이 생기고 테스트가 실패한다(`Expected size: 1 but was: 0`). 조건부 UPDATE는 두 번 시작하는 것은 막아도 아무도 시작하지 않는 것은 막지 못한다.
- **대결 중에 api를 껐다 켜기.** 두 탭 위에 "실시간 소식을 받지 못하고 있어요. 다시 연결하는 중이에요."가 뜨고, `npm run dev`의 터미널에는 `ws proxy error`가 찍힌다. 그동안 제출하면 "api 서버에 연결할 수 없어요."가 나온다. 남은 시간은 그대로 흐른다. api가 다시 뜨면 두 탭이 3초 안에 다시 연결하면서 화면을 GET으로 맞추고 안내가 사라진다. 종료 시각은 DB에 있으므로 다시 뜬 api의 스케줄러가 이어서 대결을 끝낸다.
- **version 올리기를 하나 빼 보기(4단계).** 탭 없이 테스트로 본다. `BattleService.submit`의 `repository.bumpVersion(battleId);`를 지우고 `./gradlew :api:test --tests '*BattleFinishRaceTest'`를 돌리면 56개 중 6개가 실패한다. 완성 조건의 `OPTIMISTIC S5_SUBMIT_AT_THE_LAST_MOMENT`는 시간 안에 받은 제출이 채점 중인데 TIME_UP으로 끝났다고(`PREMATURE_FINISH`) 알리고, 마감 직전 제출을 래치로 한 가지 순서로만 만든 테스트는 `expected: FINISHING but was: FINISHED`로 실패한다. 따라잡을 수 없음이 막 맞은 틈에 진 사람의 제출과 겹친 기권은 제출이 올린 version이 없으니 기다린 뒤에도 끝내기가 1행이 되어, 시간 안에 받은 제출을 두고 OPPONENT_CANNOT_WIN으로 끝내고 기권을 `BATTLE_OVER`로 거절한다. 나머지 셋은 제출이 version을 올려야 충돌이 생기는 테스트(시도를 다 써서 그만두기, 그 틈의 기권, 기권의 `BATTLE_BUSY`)라서 함께 실패한다. 예외도 데드락도 없이 틀린 끝이 커밋된다는 것을 본다. 다 봤으면 지운 줄을 되돌린다.

## 테스트

| 명령 | 하는 일 |
| --- | --- |
| `./gradlew build` | 전체 빌드와 테스트 449개(api 304, judge-core 102, judge-worker 28, common 15. 2분 15초쯤). Docker가 켜져 있어야 한다. Testcontainers가 MySQL과 RabbitMQ를 띄우고, 채점 테스트는 채점 이미지를 먼저 만든 뒤 진짜 컨테이너로 채점한다 |
| `./gradlew :api:test --tests '*RealWorkerEndToEndTest' --rerun` | 2단계 완성 조건. 워커 jar와 채점 이미지를 만든 뒤 진짜 워커를 자식 JVM으로 띄워 채점 중에 `kill -9` 하고, 결과가 한 번만 반영되는지 본다(30초쯤). 워커의 로그는 `api/build/judge-worker-logs/`에 남는다. `--rerun`을 빼면 입력이 지난번과 같을 때 Gradle이 지난 결과를 다시 쓴다(UP-TO-DATE, 빌드 폴더를 지웠으면 빌드 캐시의 FROM-CACHE). 그러면 워커를 띄우지도 죽이지도 않고 BUILD SUCCESSFUL이 나온다 |
| `./gradlew :api:test --tests '*BattleEndToEndTest' --rerun` | 3단계 완성 조건. 브라우저 탭 두 개가 하는 그대로, 두 사람이 HTTP로 로그인하고 받은 JWT로 STOMP에 연결해 대결 한 판(CE, WA, 힌트, 정답 둘)을 끝까지 둔다. 두 사람이 받은 소식의 순서와 JSON 모양, 점수, 승자, 끝났다는 소식이 사람마다 한 번만 오는지, 그 소식을 1초마다 도는 스케줄러가 아니라 마지막 채점 결과를 반영한 쪽이 보냈는지 본다(이것만 돌리면 Spring을 띄우는 시간까지 20초쯤). 채점은 `FakeWorker`가, 시간은 손으로 돌리는 `TestClock`이 한다 |
| `./gradlew :api:test --tests '*BattleFinishRaceTest' --rerun` | 4단계 완성 조건(56개). 끝내기 방법 셋과 상황 여섯마다 한꺼번에 놓는 판(S1~S5는 요청 100개, S6은 채점 결과 둘)을 3판씩 돌려, 종료 소식이 한 번인지, 소식이 DB와 같은지, 끝 상태가 같은 일을 하나씩 한 어떤 순서의 결과와 같은지, 끝낼 때를 만든 채점 결과나 기권이 끝냈는지 본다. 래치로 한 가지 순서로만 일어나게 만든 판으로 순진한 방법은 매번 틀리고 세 방법은 매번 맞는 것도 본다. 마감 직전 제출, 한 사람의 결과 둘이 겹친 뒤의 기권, FINISHING의 마지막 결과 둘, 첫 잡기를 놓친 뒤 다시 하는 결과, 시계가 늦은 다른 서버의 조건부 UPDATE, 낙관적 락이 시도를 다 쓴 틈의 기권, 따라잡을 수 없음이 막 맞은 틈의 기권(진 사람이나 규칙으로 이기는 사람이 혼자 할 때와, 진 사람의 제출과 겹칠 때)이다. 요청이 대결 행을 정말 기다리는지는 InnoDB의 잠금 기다림으로 본다(이것만 돌리면 Spring을 띄우는 시간까지 30초 남짓) |
| `./gradlew :api:concurrencyLab` | 4단계 동시성 실험. 같은 판을 방법 여섯과 상황 여섯마다 여러 번 돌려 `api/build/reports/concurrency-lab/results.md`에 표를 남긴다. `./gradlew build`에는 들지 않는다(위 "동시성 실험") |
| `./gradlew :common:checkProblems` | `problems/` 형식 검사 |
| `cd web && npm run build && npm run lint` | 타입 검사, 빌드, lint |

## 폴더

```
api/                REST API (Spring Boot 4.1). 로그인, 문제 조회, 연습 제출, 아웃박스 릴레이, 채점 결과 반영, 1:1 대결(REST, STOMP, 1초마다 도는 확인), 시작할 때 문제 동기화와 끝나지 않은 제출 다시 보내기
judge-core/         채점 엔진. 제출마다 Docker 컨테이너를 띄우고 판정한다. Spring에 의존하지 않는다
judge-images/java/  채점 이미지(Dockerfile)와 컨테이너 안에서 도는 runner. 자세한 건 judge-images/java/README.md
judge-worker/       채점 워커. RabbitMQ에서 받은 요청을 judge-core로 채점하고 결과를 돌려보낸다. DB에는 접근하지 않는다
common/             api, 채점 엔진, 워커가 함께 쓰는 코드. 문제 폴더 읽기, 채점 메시지와 큐 이름
problems/           문제 5개와 _template. 형식은 problems/README.md
web/                React + Vite 화면. 자세한 건 web/README.md
docs/adr/           결정과 그 근거를 남긴 기록(ADR). 0001은 대결을 끝내는 방법(4단계)
docker-compose.yml  MySQL 8.4, RabbitMQ 4, Redis 7
```

## 0단계에서 읽어 볼 곳

경로의 `api/…`는 `api/src/main/java/com/codingbattle/api/`, 테스트는 `api/src/test/java/com/codingbattle/api/`다.

| 주제 | 파일 | 볼 것 |
| --- | --- | --- |
| JWT 발급과 검증 | `api/…/auth/JwtTokenService.java`, `api/…/config/SecurityConfig.java` | HS256 고정, 발급자·만료 검사, 로그인 요청은 Authorization 헤더를 읽지 않음 |
| 같은 닉네임 동시 가입 | `api/…/user/UserService.java` | UNIQUE 키와 `REQUIRES_NEW`로 경쟁을 처리하는 법 |
| 에러 응답 형식 | `api/…/support/ErrorCode.java`, `GlobalExceptionHandler.java`, `ApiErrorController.java` | RFC 9457 problem+json, `/error`로 다시 가는 요청 |
| 문제 동기화 | `api/…/problem/ProblemSyncService.java` | 시작할 때 upsert, 형식이 틀리면 시작을 멈춤 |
| DB 마이그레이션 | `api/src/main/resources/db/migration/` | Flyway V1(테이블), V2(slug 대소문자 구분) |
| 통합 테스트 | 테스트의 `TestcontainersConfiguration.java`, `IntegrationTest.java` | `@IntegrationTest`를 붙인 테스트는 진짜 MySQL과 RabbitMQ 컨테이너를 하나씩 같이 쓰고, 채점 요청은 `FakeWorker`가 받음. 진짜 워커를 띄우는 `RealWorkerEndToEndTest`만 설정이 달라 컨텍스트와 컨테이너를 따로 띄움 |
| 시각 저장 | 테스트의 `UtcStorageTest.java` | DB에는 UTC로 저장 |
| 문제 폴더 형식 | `common/src/main/java/com/codingbattle/common/problem/ProblemLoader.java` | 형식 검사, 테스트셋 해시 |
| 웹 로그인 상태 | `web/src/auth/authStore.ts`, `web/src/api/client.ts` | 탭별 sessionStorage, 401이면 로그인 화면으로 |

## 1단계에서 읽어 볼 곳

경로의 `judge/…`는 `judge-core/src/main/java/com/codingbattle/judge/`, `submission/…`는 `api/src/main/java/com/codingbattle/api/submission/`이다.

| 주제 | 파일 | 볼 것 |
| --- | --- | --- |
| 컨테이너 하나로 채점하기 | `judge/DockerJudge.java`, `judge/JudgeSession.java` | `docker create` + `docker start -a -i`, 채점이 어떻게 끝나든 컨테이너를 지우는 법, 전체 제한 시간 |
| 컨테이너 안의 runner | `judge-images/java/runner/JudgeRunner.java`, `judge-images/java/README.md` | 테스트마다 새 JVM을 nobody로 띄우기, 남은 프로세스를 스레드까지 살펴 정리하기, 옵션마다 이유 |
| 판정 | `judge/TestCaseJudge.java`, `judge/OutputComparator.java` | AC·WA·TLE·MLE·RE를 가르는 기준. 기대 출력은 컨테이너에 넣지 않고 호스트에서 비교 |
| 제한 값 | `judge/SandboxLimits.java` | 메모리·프로세스 수·출력 한도를 어떻게 잡았는지(잰 값) |
| 악성 코드 | `judge-core/src/test/…/MaliciousSubmissionJudgeTest.java` | 무한 루프, fork bomb부터 runner를 멈추고 결과를 위조하는 공격, 네이티브 코드로 띄운 프로세스로 시간 제한을 피하는 공격까지 |
| 상태 바꾸기 | `submission/SubmissionStatusUpdater.java` | PENDING → JUDGING → DONE을 조건부 UPDATE로. 2단계의 멱등 처리로 이어진다 |
| DB | `api/src/main/resources/db/migration/V3__create_submissions.sql` | 내 제출 목록을 정렬까지 한 번에 찾는 인덱스 |
| 화면 | `web/src/editor/CodeEditor.tsx`, `web/src/submission/useJudge.ts` | Monaco를 CDN 없이 묶기, 1초 간격 폴링과 정리 |

1단계에서 api 안의 스레드로 채점하던 코드(`JudgeQueue`, `SubmissionJudger`, `InterruptedSubmissionRecovery`)는 2단계에서 워커와 큐로 바꾸며 지웠다. 다시 켜질 때 멈춘 제출을 챙기는 일은 2단계의 `UnfinishedSubmissionResender`가 잇는다. 1단계는 그런 제출을 SYSTEM_ERROR로 끝냈고, 2단계는 채점 요청을 다시 보낸다. 커밋한 뒤에 채점 스레드로 넘기던 방법이나 1단계가 멈춘 제출을 끝내던 방법은 1단계 커밋에서 볼 수 있다(예: `git show 3f1380b:api/src/main/java/com/codingbattle/api/submission/JudgeQueue.java`).

## 2단계에서 읽어 볼 곳

경로의 `outbox/…`는 `api/src/main/java/com/codingbattle/api/outbox/`, `submission/…`는 `api/src/main/java/com/codingbattle/api/submission/`, `worker/…`는 `judge-worker/src/main/java/com/codingbattle/worker/`, `common/…`는 `common/src/main/java/com/codingbattle/common/judge/`다.

| 주제 | 파일 | 볼 것 |
| --- | --- | --- |
| 제출과 채점 요청을 한 트랜잭션에 | `submission/SubmissionService.java`, `outbox/OutboxRepository.java`, `api/src/main/resources/db/migration/V4__create_outbox_events.sql` | 둘을 함께 커밋하는 이유, `MANDATORY`로 트랜잭션 밖에서 저장하는 실수 막기, 안 보낸 행만 찾는 인덱스 |
| 아웃박스 릴레이 | `outbox/OutboxRelay.java` | publisher confirm을 받은 뒤에만 `sent_at`, 돌려받은 메시지(return) 가려내기, RabbitMQ에 닿지 못하면 잠시 쉬기, 행을 잠그지 않아도 되는 이유와 api가 두 대일 때 |
| 큐 네 개 | `common/…/JudgeQueues.java`, `api/…/config/RabbitConfig.java`, `worker/RabbitConfiguration.java` | quorum queue, 배달 한도와 DLQ, 기본 교환기, `__TypeId__` 없이 매개변수 타입으로 읽는 변환기 |
| 메시지 형식 | `common/…/JudgeRequestMessage.java`, `common/…/JudgeResultMessage.java` | 워커가 DB 없이 채점하도록 담는 것, JUDGING과 DONE |
| 워커의 수동 ack | `worker/JudgeRequestListener.java`, `worker/JudgeResultPublisher.java`, `judge-worker/src/main/resources/application.yml` | prefetch 1, DONE이 확인된 뒤에 ack, reject와 nack의 차이, `kill -9`·Ctrl+C·`kill <pid>`가 각각 하는 일, 끄는 중에 나온 SYSTEM_ERROR를 돌려놓는 이유 |
| 테스트셋 해시 확인 | `worker/SubmissionJudger.java` | 해시가 다르면 채점하지 않기, 채점한 뒤에 한 번 더 확인하기, `problems/` 밖을 가리키는 slug 막기 |
| 결과를 한 번만 반영 | `submission/JudgeResultListener.java`, `submission/JudgeResultService.java`, `submission/SubmissionStatusUpdater.java`, `submission/SubmissionJudgedEvent.java` | 조건부 UPDATE, 1행일 때만 이벤트, 반영을 마친 뒤에 ack |
| 끝내 채점하지 못한 요청 | `submission/JudgeRequestDeadLetterListener.java` | `judge.request.dlq`에서 받아 SYSTEM_ERROR로 끝내기 |
| 끝나지 않은 제출 다시 보내기 | `submission/UnfinishedSubmissionResender.java` | 메시지를 잃은 제출과 1단계가 남긴 제출, 1단계처럼 끝내지 않고 다시 채점하는 이유, 중복 채점이라는 대가, 뜨는 동안 들어온 제출은 빼는 이유 |
| 바깥에서 끊긴 채점 | `judge-core/src/main/java/com/codingbattle/judge/JudgeResult.java`, `JudgeSession.java`, `DockerJudge.java` | `interrupted`로 "다시 채점하면 되는 결과"를 가려 요청을 돌려놓기, docker 종료 코드 130·143과 0을 다르게 보는 이유 |
| 테스트 | api 테스트의 `FakeWorker.java`, `submission/SubmissionJudgingTest.java`, `outbox/OutboxTest.java`, `submission/UnfinishedSubmissionResenderTest.java`, `submission/RealWorkerEndToEndTest.java`, 워커 테스트의 `JudgeRequestListenerTest.java` | 가짜 워커로 확인하는 중복·순서·DLQ·다시 보내기, 진짜 워커를 자식 JVM으로 띄워 `kill -9` 하기, 끄는 중인 워커가 SYSTEM_ERROR를 돌려놓는지 |
| 화면 | `web/src/submission/ResultPanel.tsx` | 채점 대기가 10초를 넘으면 워커를 확인해 보라는 안내 |

## 3단계에서 읽어 볼 곳

경로의 `battle/…`는 `api/src/main/java/com/codingbattle/api/battle/`, `config/…`는 `api/src/main/java/com/codingbattle/api/config/`, 테스트는 `api/src/test/java/com/codingbattle/api/`다.

| 주제 | 파일 | 볼 것 |
| --- | --- | --- |
| 대결 테이블 | `api/src/main/resources/db/migration/V5__create_battles.sql` | 저장해 두는 성적, 힌트를 연 시각을 남기는 이유, 스케줄러와 "참여 중인 대결" 찾기용 인덱스 |
| 점수 매기기 | `battle/BattleScoring.java`, 테스트의 `battle/BattleScoringTest.java` | 제출 순서대로 훑기, 채점 중인 제출에서 멈추기, CE·SYSTEM_ERROR는 벌점 없음, 정답 뒤에 연 힌트는 빼기 |
| 끝낼지 정하기 | `battle/FinishRules.java`, 테스트의 `battle/FinishRulesTest.java` | 둘 다 맞힘이 먼저, 따라잡을 수 없음(점수가 같아도 끝, 상대가 채점 중이면 기다림), 시간 종료와 FINISHING |
| 잠그고 바꾸기 | `battle/BattleRepository.java`, `battle/BattleService.java`, `battle/BattleController.java` | 대결 행을 먼저 잠그는 이유, READ COMMITTED, 조건부 UPDATE, 사용자 행 잠금(한 사람 한 대결), 나가기와 기권을 나눈 이유, 끝나는 시각부터는 기권도 받지 않는 이유, 숫자가 아닌 id도 404 |
| 심판 | `battle/BattleReferee.java`, `submission/JudgeResultService.java`, `battle/BattleFinisher.java`, `battle/PessimisticFinisher.java` | 채점 결과 트랜잭션 안에서 이벤트 받기(`MANDATORY`), 예상한 상태에서는 예외를 던지지 않는 이유, 끝내기는 한 번만. 성적을 다시 매기고 끝낼지 정해 쓰는 일은 4단계에서 `BattleFinisher`(공통)와 `PessimisticFinisher`(3단계의 방법)로 옮겼다 |
| 커밋한 뒤에 알리기 | `battle/BattleNotifier.java`, `battle/BattleMessage.java` | 트랜잭션 동기화로 커밋 뒤에 보내기, 한 트랜잭션의 소식은 건 순서대로, 소식의 JSON 모양 |
| 스케줄러와 시계 | `battle/BattleTicker.java`, `config/SchedulingConfig.java`, `battle/BattleClock.java`, `config/ClockConfig.java` | 대결마다 따로 트랜잭션, WebSocket 설정이 Boot의 스케줄러를 없애는 함정, Boot가 그 스케줄러를 STOMP 채널에도 쓰는 함정, 테스트가 시계를 바꾸는 법, 밀리초 아래를 버리는 이유 |
| WebSocket 인증 | `config/WebSocketConfig.java`, `config/StompAuthorizationInterceptor.java`, `config/SecurityConfig.java` | 핸드셰이크는 토큰 없이, CONNECT에서 JWT 확인, 구독 권한과 연결마다 구독 수 제한, SEND 막기, 같은 출처만, 보내는 순서 지키기, 채널마다 따로 둔 스레드 풀 |
| 초대 코드 | `battle/InviteCodes.java` | 헷갈리는 글자 빼기, SecureRandom, UNIQUE 키에 걸리면 다시 넣기 |
| 테스트 | `battle/BattleEndToEndTest.java`, `battle/BattleFlowTest.java`, `battle/BattleConcurrencyTest.java`, `battle/BattleStompTest.java`, `BattleMessages.java`, `TestClock.java` | 탭 두 개처럼 한 판 두기, 순서가 뒤바뀐 결과와 스케줄러의 시간 종료, 동시에 준비하기와 동시에 끝내기, 같은 사람이 동시에 방 만들기·들어가기, 스케줄러가 붙잡힌 채 끝나는 시각에 온 기권, 진짜 STOMP 클라이언트로 권한과 구독 수 확인, 서버가 보낸 소식과 보낸 스레드 세기 |
| 화면 | `web/src/battle/`, `web/README.md`의 "대결 (3단계)" | 다시 연결할 때 뷰부터 받기, 뷰를 앞으로만 합치기, 서버 시계와의 차이로 남은 시간 세기 |

## 4단계에서 읽어 볼 곳

경로의 `battle/…`는 `api/src/main/java/com/codingbattle/api/battle/`, 테스트는 `api/src/test/java/com/codingbattle/api/battle/`다.

| 주제 | 파일 | 볼 것 |
| --- | --- | --- |
| 결정 | `docs/adr/0001-battle-finish-concurrency.md`, 옆 폴더 `docs/adr/0001-battle-finish-concurrency/`(표를 옮겨 온 99c 보고서와 판마다의 값) | 세 방법을 잰 표, 무엇을 지켜 주고 무엇을 요구하는지, 기본값을 비관적 락으로 둔 이유, 교차 검토가 처음 구현에서 찾은 것과 고친 것, 다시 볼 때 |
| 방법 고르기 | `battle/FinishStrategy.java`, `battle/BattleFinishers.java`, `battle/BattleFinisher.java` | 임계 구역이 어디인지(채점 결과, 스케줄러, 힌트 뒤 확인, 기권), 어느 방법이든 지키는 것(조건부 UPDATE, 잠금 순서, 커밋 뒤 소식), 채점 결과는 쓸 것이 없어 보여도 대결 행을 쥐는 까닭(`reviewResult`, 쓰기 치우침)과 확인은 그러지 않아도 되는 까닭(`review`), 한 컨텍스트 안에서 방법을 바꾸는 법 |
| 비관적 락 | `battle/PessimisticFinisher.java` | 잠그고 정한다. 확인 단계가 없는 이유와 그 대가(기다리는 동안 DB 연결을 쥔다) |
| 조건부 UPDATE | `battle/ConditionalFinisher.java` | 잠그지 않고 정하고, 상태 변화의 조건부 UPDATE로 잡고, 잡은 뒤 다시 읽어 확인하기. 마감 직전 제출 때문에 확인이 필요한 이유, 끝내기를 읽은 상태로만 잡는 까닭, 잡은 끝내기를 커밋 전에 잠금을 쥔 채 고쳐 쓰는 법, 채점 결과가 바꿀 것이 없어도 행을 잡는 까닭, 기권이 성적을 다시 매기지 않아도 되는 까닭 |
| 낙관적 락 | `battle/OptimisticFinisher.java`, `battle/FinishedBeforeForfeitException.java`, `battle/BattleRepository.java`의 버전 규칙, `api/src/main/resources/db/migration/V6__add_battle_version.sql` | version 비교, 충돌하면 쉬지 않고 바로 다시 하는 까닭, 채점 결과는 바꿀 것이 없어도 version을 쓰기, 시도를 다 쓰면 예외 없이 그만두기와 기권의 `BATTLE_BUSY`, 규칙이 이미 끝내는 대결의 기권은 그 끝내기를 쓰고 커밋한 뒤 거절하기(롤백하지 않는 예외), 대결에 딸린 것을 바꾸는 쪽이 모두 version을 올려야 하는 이유 |
| 스케줄러 멈추기와 센 값 | `battle/BattleTicker.java`, `battle/FinishStats.java` | 테스트와 실험이 1초마다 도는 확인을 멈추는 법, 방법마다 센 충돌·다시 시도·고침 |
| 테스트 | `FinishRace.java`, `BattleFinishRaceTest.java`, `SerialOracle.java`, `NaiveFinishers.java` | 요청 100개를 장벽 하나로 놓기, 직렬 순서의 결과를 모두 모으는 정답지, 누가 끝냈는지를 소식을 보낸 스레드로 가리기, 확인 단계나 version 올리기나 채점 결과의 행 잡기를 빼면 틀리는 것을 래치로 매번 보이기, 요청이 대결 행을 정말 기다리는지 InnoDB의 잠금 기다림(`performance_schema.data_lock_waits`)으로 보기 |
| 실험 | `ConcurrencyLab.java`, `api/build.gradle`의 `concurrencyLab` | 태그로 `test`에서 빼기, 방법을 섞은 순서로 돌리기, InnoDB 잠금 수와 연결 풀 대기 재기, 누가 끝냈나 세기 |

## 다음: 골라서 할 것

4단계로 설계 문서의 단계 표를 다 했다. 이제 설계 문서의 "그다음에 골라서 할 것"(랜덤 매칭, 서버 2대, 모니터링, 부하 테스트, 지연 메시지, 웜 컨테이너)에서 골라 한다. 서버 2대나 지연 메시지를 하게 되면 ADR 0001의 "다시 볼 때"를 먼저 읽는다.
