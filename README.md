# 코테 대결 (coding-battle)

노트북 한 대에서 혼자 돌려 보는 1:1 코딩 테스트 대결 서버다. 비동기 채점, 실시간 통신, 동시성을 직접 짜 보고 일부러 깨뜨려 보는 공부용 프로젝트다. 설계는 [설계 문서](https://claude.ai/artifact/DN5Fzo27KXoC3kuXpM8b6A)에 있다.

## 지금 상태: 1단계 끝

| 된 것 | 확인 방법 |
| --- | --- |
| 닉네임 로그인(JWT), 문제 목록·본문 API | `./gradlew :api:test` |
| 문제 5개: 괄호 짝 맞추기, 동전 최소 개수, 미로 탈출, 합이 K인 쌍, 구간 합 구하기 | `./gradlew :common:checkProblems` |
| 채점 엔진: 제출마다 Docker 컨테이너 하나. 5문제의 정답 풀이는 AC, 악성 코드는 의도한 판정 | `./gradlew :judge-core:test` (96개) |
| 연습 제출 API: 제출하면 api 안에서 바로 채점하고, 결과와 내 제출 목록을 조회 | `./gradlew :api:test` (113개) |
| React 화면: 로그인, 문제 목록, 문제 보기, Java 코드 편집기(Monaco), 채점 결과, 내 제출 | `cd web && npm run build` |

## 준비물

| 도구 | 버전 | 메모 |
| --- | --- | --- |
| JDK | 21 | Homebrew `openjdk@21`. 터미널에서 쓰려면 아래처럼 `JAVA_HOME`을 잡는다 |
| Docker Desktop | | MySQL·RabbitMQ·Redis, Testcontainers, 제출을 채점하는 컨테이너가 쓴다 |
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

```bash
cd web && npm install && npm run dev
```

브라우저에서 http://localhost:5173 을 연다.

- api는 `127.0.0.1:8080`에서만 열린다. 시작할 때 `problems/` 폴더를 읽어 DB에 반영하고, 로그에 `Synced problems ... 5 unchanged`처럼 찍는다.
- compose 포트도 모두 `127.0.0.1`에만 열린다. MySQL은 `battle`/`battle`, RabbitMQ 관리 화면은 http://localhost:15672 (`battle`/`battle`)이다.
- 로그인 정보는 탭마다 따로라서 탭 두 개에 서로 다른 닉네임으로 로그인할 수 있다.
- 제출하면 api가 Docker 컨테이너를 띄워 바로 채점한다. 채점 이미지가 없으면 api가 시작할 때 로그에 WARN을 남기고, 제출은 SYSTEM_ERROR가 된다. 이미지가 이 코드보다 옛것이면(runner의 프로토콜 버전이 다르면) 제출은 SYSTEM_ERROR "채점 이미지가 이 채점기와 맞지 않아요"가 된다. 위의 `./gradlew :judge-core:buildJudgeImage`로 다시 만든다.
- 채점하는 도중에 api를 끄면(Ctrl+C, IntelliJ의 Stop) 그 제출은 SYSTEM_ERROR "채점이 중단됐어요."로 끝난다. 끄는 신호가 채점 컨테이너에 붙은 docker 명령에도 가기 때문이다. 대기열에서 기다리던 제출은 다음에 api를 켤 때 SYSTEM_ERROR로 끝난다. `kill <api의 pid>`처럼 JVM에만 신호를 보내면 채점 중인 제출이 끝나기를 30초까지 기다린다.
- 코드 초안은 이 브라우저에 닉네임·문제별로 저장된다.

### 채점 설정

`api/src/main/resources/application.yml`의 `app.judge`에서 바꾼다.

| 설정 | 기본값 | 뜻 |
| --- | --- | --- |
| `docker-command` | `docker` | docker 실행 파일. IntelliJ처럼 PATH가 다른 곳에서 띄워 못 찾으면 절대 경로(예: `/usr/local/bin/docker`)로 바꾼다 |
| `image` | `coding-battle/judge-java:1` | 채점 이미지 |
| `concurrency` | `2` | 동시에 채점하는 제출 수. 제출 하나가 컨테이너 하나를 띄운다 |
| `queue-capacity` | `20` | 채점을 기다릴 수 있는 제출 수. 넘치면 새 제출은 바로 SYSTEM_ERROR로 끝난다 |

## 테스트

| 명령 | 하는 일 |
| --- | --- |
| `./gradlew build` | 전체 빌드와 테스트 222개(1분쯤). Docker가 켜져 있어야 한다. Testcontainers가 MySQL을 띄우고, 채점 테스트는 채점 이미지를 먼저 만든 뒤 진짜 컨테이너로 채점한다 |
| `./gradlew :common:checkProblems` | `problems/` 형식 검사 |
| `cd web && npm run build && npm run lint` | 타입 검사, 빌드, lint |

## 폴더

```
api/                REST API (Spring Boot 4.1). 로그인, 문제 조회, 연습 제출과 채점, 시작할 때 문제 동기화
judge-core/         채점 엔진. 제출마다 Docker 컨테이너를 띄우고 판정한다. Spring에 의존하지 않는다
judge-images/java/  채점 이미지(Dockerfile)와 컨테이너 안에서 도는 runner. 자세한 건 judge-images/java/README.md
judge-worker/       채점 워커. 지금은 뜨기만 한다 (2단계에서 RabbitMQ로 받아 judge-core로 채점)
common/             api, 채점 엔진, 워커가 함께 쓰는 문제 폴더 읽기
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
| 통합 테스트 | 테스트의 `TestcontainersConfiguration.java`, `IntegrationTest.java` | `@IntegrationTest`를 붙인 테스트는 진짜 MySQL 컨테이너 하나를 같이 씀. 진짜 채점기를 쓰는 `RealJudgeEndToEndTest`만 설정이 달라 컨텍스트와 MySQL을 하나 더 띄움 |
| 시각 저장 | 테스트의 `UtcStorageTest.java` | DB에는 UTC로 저장 |
| 문제 폴더 형식 | `common/src/main/java/com/codingbattle/common/problem/ProblemLoader.java` | 형식 검사, 테스트셋 해시 |
| 웹 로그인 상태 | `web/src/auth/authStore.ts`, `web/src/api/client.ts` | 탭별 sessionStorage, 401이면 로그인 화면으로 |

## 1단계에서 읽어 볼 곳

경로의 `judge/…`는 `judge-core/src/main/java/com/codingbattle/judge/`, `submission/…`는 `api/src/main/java/com/codingbattle/api/submission/`이다.

| 주제 | 파일 | 볼 것 |
| --- | --- | --- |
| 컨테이너 하나로 채점하기 | `judge/DockerJudge.java`, `judge/JudgeSession.java` | `docker create` + `docker start -a -i`, 무슨 일이 있어도 컨테이너를 지우는 법, 전체 제한 시간 |
| 컨테이너 안의 runner | `judge-images/java/runner/JudgeRunner.java`, `judge-images/java/README.md` | 테스트마다 새 JVM을 nobody로 띄우기, 남은 프로세스를 스레드까지 살펴 정리하기, 옵션마다 이유 |
| 판정 | `judge/TestCaseJudge.java`, `judge/OutputComparator.java` | AC·WA·TLE·MLE·RE를 가르는 기준. 기대 출력은 컨테이너에 넣지 않고 호스트에서 비교 |
| 제한 값 | `judge/SandboxLimits.java` | 메모리·프로세스 수·출력 한도를 어떻게 잡았는지(잰 값) |
| 악성 코드 | `judge-core/src/test/…/MaliciousSubmissionJudgeTest.java` | 무한 루프, fork bomb부터 runner를 멈추고 결과를 위조하는 공격, 네이티브 코드로 띄운 프로세스로 시간 제한을 피하는 공격까지 |
| 제출에서 채점까지 | `submission/SubmissionService.java`, `JudgeQueue.java`, `SubmissionJudger.java` | 커밋한 뒤에 채점 스레드로 넘기기, 대기열이 가득 찼을 때 |
| 상태 바꾸기 | `submission/SubmissionStatusUpdater.java` | PENDING → JUDGING → DONE을 조건부 UPDATE로. 2단계의 멱등 처리로 이어진다 |
| 서버가 다시 켜졌을 때 | `submission/InterruptedSubmissionRecovery.java` | 채점하다 멈춘 제출을 SYSTEM_ERROR로 끝내기 |
| DB | `api/src/main/resources/db/migration/V3__create_submissions.sql` | 내 제출 목록을 정렬까지 한 번에 찾는 인덱스 |
| 화면 | `web/src/editor/CodeEditor.tsx`, `web/src/submission/useJudge.ts` | Monaco를 CDN 없이 묶기, 1초 간격 폴링과 정리 |

## 다음: 2단계 (큐로 채점)

채점을 judge-worker로 옮기고 RabbitMQ로 잇는다. 아웃박스, publisher confirm, 수동 ack, DLQ를 붙여서, 채점 중에 워커를 `kill -9` 해도 같은 결과가 두 번 와도 결과가 한 번만 반영되면 끝이다.
