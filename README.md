# 코테 대결 (coding-battle)

노트북 한 대에서 혼자 돌려 보는 1:1 코딩 테스트 대결 서버다. 비동기 채점, 실시간 통신, 동시성을 직접 짜 보고 일부러 깨뜨려 보는 공부용 프로젝트다. 설계는 [설계 문서](https://claude.ai/artifact/DN5Fzo27KXoC3kuXpM8b6A)에 있다.

## 지금 상태: 2단계 끝

| 된 것 | 확인 방법 |
| --- | --- |
| 닉네임 로그인(JWT), 문제 목록·본문 API | `./gradlew :api:test` |
| 문제 5개: 괄호 짝 맞추기, 동전 최소 개수, 미로 탈출, 합이 K인 쌍, 구간 합 구하기 | `./gradlew :common:checkProblems` |
| 채점 엔진: 제출마다 Docker 컨테이너 하나. 5문제의 정답 풀이는 AC, 악성 코드는 의도한 판정 | `./gradlew :judge-core:test` (102개) |
| 연습 제출 API: 제출과 채점 요청을 한 트랜잭션에 저장(아웃박스)하고, 큐로 돌아온 채점 결과를 한 번만 반영. 다시 켤 때 끝나지 않은 제출의 채점 요청을 다시 보냄. 결과와 내 제출 목록 조회 | `./gradlew :api:test` (131개) |
| 채점 워커: RabbitMQ에서 채점 요청을 하나씩 받아 Docker로 채점하고, 결과를 보낸 것이 확인된 뒤에야 요청을 ack | `./gradlew :judge-worker:test` (28개) |
| 2단계 완성 조건: 채점 중에 워커를 `kill -9` 해도, 같은 결과를 두 번 보내도 결과가 한 번만 반영 | `./gradlew :api:test --tests '*RealWorkerEndToEndTest' --rerun` |
| React 화면: 로그인, 문제 목록, 문제 보기, Java 코드 편집기(Monaco), 채점 결과, 내 제출, 채점 대기가 길면 워커를 확인하라는 안내 | `cd web && npm run build` |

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

- api는 `127.0.0.1:8080`에서만 열린다. 시작할 때 `problems/` 폴더를 읽어 DB에 반영하고, 로그에 `Synced problems ... 5 unchanged`처럼 찍는다.
- compose 포트도 모두 `127.0.0.1`에만 열린다. MySQL은 `battle`/`battle`, RabbitMQ 관리 화면은 http://localhost:15672 (`battle`/`battle`)이다.
- 로그인 정보는 탭마다 따로라서 탭 두 개에 서로 다른 닉네임으로 로그인할 수 있다.
- 채점은 워커가 한다. 워커는 RabbitMQ의 `judge.request` 큐에서 채점 요청을 받아 Docker 컨테이너로 채점하고, 결과를 `judge.result` 큐로 보낸다. api는 그 결과를 받아 DB에 반영한다. api에는 Docker도 채점 이미지도 필요 없다.
- 워커를 켜지 않으면 제출은 "채점 대기 중"(PENDING)에 머문다. 에러가 아니라 채점 요청이 `judge.request`에서 차례를 기다리는 것이다(관리 화면에서 그 큐의 Ready가 는다). 10초가 지나면 화면에 워커를 확인해 보라는 안내가 뜬다. 나중에 워커를 켜면 쌓인 요청을 차례로 채점하고, 화면은 그동안에도 결과를 물어보고 있으므로 다시 제출하지 않아도 결과가 나온다.
- 채점 이미지가 없으면 워커가 시작할 때 로그에 WARN을 남기고, 그 워커가 받은 요청은 SYSTEM_ERROR가 된다. 이미지가 이 코드보다 옛것이면(runner의 프로토콜 버전이 다르면) SYSTEM_ERROR "채점 이미지가 이 채점기와 맞지 않아요"가 된다. 위의 `./gradlew :judge-core:buildJudgeImage`로 다시 만든다.
- 채점하는 도중에 api를 꺼도 채점은 워커에서 계속된다. 결과는 `judge.result`에 남아 있다가 api가 다시 뜨면 반영된다.
- api는 뜰 때마다 그 전에 들어와 아직 끝나지 않은 제출(PENDING, JUDGING)의 채점 요청을 다시 보낸다. 큐에서 메시지가 사라졌어도 api를 다시 켜면 그 제출이 채점되게 하려는 것이다(아래 "채점 요청이 가는 길"). 대신 요청이나 결과가 멀쩡히 큐에 남아 있던 제출도 다시 보내서 한 번 더 채점할 수 있다. 예를 들어 워커를 끈 채 api만 다시 켜면 같은 요청이 둘이 되고 그 제출은 두 번 채점되지만, 결과는 처음 반영한 것만 남는다. api 로그에는 `Re-sending judge requests of unfinished submissions: ...`가 찍힌다.
- 워커를 끄는 방법에 따라 하던 채점이 다르게 끝난다. 터미널의 Ctrl+C(`bootRun`이든 `java -jar`든)나 IntelliJ의 Stop은 끄는 신호가 채점 중인 docker 명령(`docker create`, `docker start`)에도 가서 채점이 바로 끊긴다. 워커는 결과를 보내지 않고 요청을 큐에 돌려놓은 뒤 꺼지고(배달 실패로 세지 않는다), 다른 워커나 다음에 뜬 워커가 처음부터 다시 채점한다. 끄기 시작한 뒤에 나온 SYSTEM_ERROR도 신호 때문일 수 있어서 보내지 않고 같은 식으로 돌려놓는다. 끄는 동안 끝난 다른 판정(AC, WA 등)은 그대로 보낸다. `kill <워커의 pid>`처럼 JVM에만 신호를 보내면 docker 명령은 신호를 받지 않아 채점이 이어진다. 워커는 채점 중인 요청이 끝나기를 30초까지 기다렸다가 결과를 보내고 꺼진다(이때도 SYSTEM_ERROR는 돌려놓는다. 30초를 넘기면 요청을 ack하지 않은 채 꺼져서 다음 워커가 다시 채점한다). `kill -9`는 아래 "직접 깨뜨려 보기"에서 해 본다.
- RabbitMQ가 꺼져 있어도 api는 뜨고 제출도 받는다. 채점 요청은 아웃박스에 쌓였다가 RabbitMQ가 다시 뜨면 나간다. 그동안 `/actuator/health`는 DOWN(503)이다.
- RabbitMQ의 큐와 메시지는 `rabbitmq-data` 볼륨에 남아서, `docker compose down` 뒤 `up -d`로 컨테이너를 새로 만들어도 그대로다. RabbitMQ는 데이터를 호스트 이름이 든 폴더(`rabbit@rabbitmq`)에 두는데, `docker-compose.yml`이 호스트 이름을 `rabbitmq`로 정해 두었기 때문이다. 정해 두지 않으면 새 컨테이너가 빈 노드로 시작해 큐의 메시지를 잃는다.
- DB를 지울 때는 RabbitMQ도 함께 비운다. 제출 번호가 1부터 다시 매겨져서, 큐에 남아 있던 옛 요청과 결과가 같은 번호의 새 제출에 반영될 수 있기 때문이다. `docker compose down -v`는 `mysql-data`와 `rabbitmq-data` 볼륨을 함께 지운다. DB만 지웠다면 api와 워커를 끈 채 관리 화면에서 `judge.`로 시작하는 큐 네 개를 모두 비운(Purge Messages) 뒤 다시 켠다.
- 코드 초안은 이 브라우저에 닉네임·문제별로 저장된다.

### 설정

api는 `api/src/main/resources/application.yml`의 `app.outbox`에서 아웃박스 릴레이를 정한다.

| 설정 | 기본값 | 뜻 |
| --- | --- | --- |
| `relay-interval` | `500ms` | 앞 차례가 끝나고 이만큼 쉰 뒤 아직 보내지 않은 채점 요청을 다시 찾는다 |
| `batch-size` | `100` | 한 차례에 보내는 최대 요청 수 |
| `confirm-timeout` | `5s` | RabbitMQ가 받았다고 확인해 주기를 기다리는 시간. 넘기면 보내지 못한 것으로 치고 다음 차례에 다시 보낸다 |
| `connect-retry-delay` | `5s` | RabbitMQ에 연결하지 못했을 때 다시 해 보기 전에 쉬는 시간 |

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
7. DONE이 1행을 바꿨을 때만 `SubmissionJudgedEvent`가 난다. 지금은 받는 곳이 없고, 3단계에서 대결 점수 계산과 WebSocket 알림이 여기에 붙는다.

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

## 테스트

| 명령 | 하는 일 |
| --- | --- |
| `./gradlew build` | 전체 빌드와 테스트 276개(api 131, judge-core 102, judge-worker 28, common 15. 1분 반쯤). Docker가 켜져 있어야 한다. Testcontainers가 MySQL과 RabbitMQ를 띄우고, 채점 테스트는 채점 이미지를 먼저 만든 뒤 진짜 컨테이너로 채점한다 |
| `./gradlew :api:test --tests '*RealWorkerEndToEndTest' --rerun` | 2단계 완성 조건. 워커 jar와 채점 이미지를 만든 뒤 진짜 워커를 자식 JVM으로 띄워 채점 중에 `kill -9` 하고, 결과가 한 번만 반영되는지 본다(30초쯤). 워커의 로그는 `api/build/judge-worker-logs/`에 남는다. `--rerun`을 빼면 입력이 지난번과 같을 때 Gradle이 지난 결과를 다시 쓴다(UP-TO-DATE, 빌드 폴더를 지웠으면 빌드 캐시의 FROM-CACHE). 그러면 워커를 띄우지도 죽이지도 않고 BUILD SUCCESSFUL이 나온다 |
| `./gradlew :common:checkProblems` | `problems/` 형식 검사 |
| `cd web && npm run build && npm run lint` | 타입 검사, 빌드, lint |

## 폴더

```
api/                REST API (Spring Boot 4.1). 로그인, 문제 조회, 연습 제출, 아웃박스 릴레이, 채점 결과 반영, 시작할 때 문제 동기화와 끝나지 않은 제출 다시 보내기
judge-core/         채점 엔진. 제출마다 Docker 컨테이너를 띄우고 판정한다. Spring에 의존하지 않는다
judge-images/java/  채점 이미지(Dockerfile)와 컨테이너 안에서 도는 runner. 자세한 건 judge-images/java/README.md
judge-worker/       채점 워커. RabbitMQ에서 받은 요청을 judge-core로 채점하고 결과를 돌려보낸다. DB에는 접근하지 않는다
common/             api, 채점 엔진, 워커가 함께 쓰는 코드. 문제 폴더 읽기, 채점 메시지와 큐 이름
problems/           문제 5개와 _template. 형식은 problems/README.md
web/                React + Vite 화면. 자세한 건 web/README.md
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

## 다음: 3단계 (대결)

방을 만들고 6자리 초대 코드로 상대가 들어와, 둘 다 준비하면 30분 타이머가 돈다. 결과가 처음 반영될 때 나는 `SubmissionJudgedEvent`에 점수 계산과 종료 조건 확인을 붙이고, 상대의 제출과 판정, 방 상태를 STOMP(WebSocket)로 두 탭에 알린다. 브라우저 탭 두 개로 한 판을 끝까지 진행하면 끝이다.
