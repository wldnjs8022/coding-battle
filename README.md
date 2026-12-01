# 코테 대결 (coding-battle)

노트북 한 대에서 혼자 돌려 보는 1:1 코딩 테스트 대결 서버다. 비동기 채점, 실시간 통신, 동시성을 직접 짜 보고 일부러 깨뜨려 보는 공부용 프로젝트다. 설계는 [설계 문서](https://claude.ai/artifact/DN5Fzo27KXoC3kuXpM8b6A)에 있다.

## 지금 상태: 0단계 끝

| 된 것 | 확인 방법 |
| --- | --- |
| 닉네임 로그인(JWT), 문제 목록·본문 API | `./gradlew :api:test` (71개) |
| 문제 5개: 괄호 짝 맞추기, 동전 최소 개수, 미로 탈출, 합이 K인 쌍, 구간 합 구하기 | `./gradlew :common:checkProblems` |
| React 화면: 로그인, 문제 목록, 문제 보기 | `cd web && npm run build` |

## 준비물

| 도구 | 버전 | 메모 |
| --- | --- | --- |
| JDK | 21 | Homebrew `openjdk@21`. 터미널에서 쓰려면 아래처럼 `JAVA_HOME`을 잡는다 |
| Docker Desktop | | MySQL·RabbitMQ·Redis와 Testcontainers가 쓴다 |
| Node | 22.12 이상 (24로 확인) | `web/` |

Homebrew의 `openjdk@21`은 PATH에 저절로 잡히지 않는다. 터미널에서 `./gradlew`를 쓰기 전에 실행한다(`~/.zshrc`에 넣어 두면 편하다).

```bash
export JAVA_HOME=$(brew --prefix openjdk@21)/libexec/openjdk.jdk/Contents/Home
```

IntelliJ에서는 Project SDK와 Gradle JVM을 21로 고르면 된다.

## 실행

프로젝트 루트에서 차례로 실행한다.

```bash
docker compose up -d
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

## 테스트

| 명령 | 하는 일 |
| --- | --- |
| `./gradlew build` | 전체 빌드와 테스트 84개. Docker가 켜져 있어야 한다(Testcontainers가 MySQL을 띄운다) |
| `./gradlew :common:checkProblems` | `problems/` 형식 검사 |
| `cd web && npm run build && npm run lint` | 타입 검사, 빌드, lint |

## 폴더

```
api/                REST API (Spring Boot 4.1). 로그인, 문제 조회, 시작할 때 문제 동기화
judge-worker/       채점 워커. 지금은 뜨기만 한다 (2단계에서 RabbitMQ 소비)
common/             api와 워커가 함께 쓰는 문제 폴더 읽기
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
| 통합 테스트 | 테스트의 `TestcontainersConfiguration.java`, `IntegrationTest.java` | 진짜 MySQL 컨테이너 하나를 모든 테스트가 같이 씀 |
| 시각 저장 | 테스트의 `UtcStorageTest.java` | DB에는 UTC로 저장 |
| 문제 폴더 형식 | `common/src/main/java/com/codingbattle/common/problem/ProblemLoader.java` | 형식 검사, 테스트셋 해시 |
| 웹 로그인 상태 | `web/src/auth/authStore.ts`, `web/src/api/client.ts` | 탭별 sessionStorage, 401이면 로그인 화면으로 |

## 다음: 1단계 (바로 채점)

연습 제출을 api 안에서 바로 Docker 컨테이너로 채점한다. 각 문제의 `solution/Main.java`가 AC를 받고, 악성 코드 10개가 모두 의도한 판정을 받으면 끝이다.
