# web

코테 대결의 웹 화면이다. React + TypeScript + Vite로 만들었다.
0단계에서 닉네임 로그인, 문제 목록, 문제 보기를 만들었고, 1단계에서 문제 화면에 코드 편집기(Monaco), 제출, 채점 결과, 내 제출 목록을 붙였다.
2단계에서는 채점이 api에서 채점 워커(judge-worker)로 옮겨 갔다. 화면이 서버와 주고받는 방식은 그대로이고, 채점 대기가 길어지면 워커를 확인해 보라는 안내만 붙였다.

## 실행

Node 22.12 이상이 필요하다(Node 24로 확인했다). api 서버가 8080에서 떠 있어야 하고, 채점 결과를 보려면 채점 워커(judge-worker)도 켜져 있어야 한다.
프로젝트 루트에서:

```bash
docker compose up -d mysql rabbitmq
./gradlew :api:bootRun
```

채점 워커는 다른 터미널에서, 역시 프로젝트 루트에서 켠다.

```bash
./gradlew :judge-worker:bootRun
```

그다음 이 폴더(web/)에서:

```bash
npm install   # 처음 한 번
npm run dev
```

브라우저에서 http://localhost:5173 을 연다. 닉네임을 넣으면 바로 들어가진다(처음 보는 닉네임이면 새로 만들어진다).

브라우저는 5173에만 요청하고, 개발 서버가 `/api`로 시작하는 요청을 http://localhost:8080 으로 넘겨 준다
(`vite.config.ts`의 `proxy`). 그래서 api 서버에 CORS 설정이 필요 없다. `/ws`도 같은 방식으로 넘겨 주는데, 3단계(WebSocket)부터 쓴다.

채점은 채점 워커가 Docker 컨테이너로 한다. 채점 이미지 같은 채점 쪽 준비는 루트의 README를 본다.

## 명령어

| 명령 | 하는 일 |
| --- | --- |
| `npm run dev` | 개발 서버(5173). 파일을 저장하면 화면에 바로 반영된다 |
| `npm run build` | 타입 검사(`tsc -b`) 후 배포용 파일을 `dist/`에 만든다 |
| `npm run lint` | oxlint로 검사한다. 경고가 하나라도 있으면 실패한다 |
| `npm run preview` | build 결과를 띄워 본다 |

## 폴더 구조

```
web/
  index.html              앱이 붙는 HTML 한 장
  vite.config.ts          개발 서버 포트, /api와 /ws 프록시, 빌드 청크 크기 경고 기준
  .oxlintrc.json          lint 규칙
  public/favicon.svg
  src/
    main.tsx              시작점. 라우터를 붙이고 App을 그린다
    App.tsx               주소별로 보여 줄 화면 (라우트 표)
    index.css             모든 스타일. 맨 위에 색 변수와 어두운 테마
    api/
      types.ts            서버 계약의 요청, 응답 타입
      client.ts           fetch 래퍼(apiFetch), ApiError, login(), createSubmission(), getSubmission()
      useApi.ts           GET 요청 훅. loading / error / success 상태를 돌려준다. refreshKey로 다시 불러온다
    auth/
      authStore.ts        로그인 상태. 탭마다 sessionStorage에 저장하고 바뀌면 화면을 다시 그린다
      RequireAuth.tsx     로그인한 사람만 들여보내는 컴포넌트
    components/
      Layout.tsx          헤더(앱 이름, 닉네임, 로그아웃) + 본문. 문제 화면에서는 더 넓게 쓴다
      ProblemLimits.tsx   "시간 제한 2초 · 메모리 제한 256MB"
    editor/
      CodeEditor.tsx      Monaco 편집기. Monaco를 직접 다루는 코드는 이 파일에만 있다
      useDraft.ts         문제별 초안과 마지막으로 제출하거나 불러온 코드(localStorage), 처음 코드(STARTER_CODE)
    submission/
      ProblemWorkspace.tsx  문제 화면의 편집기 쪽: 편집기, 제출 버튼, 채점 결과, 내 제출
      useJudge.ts         제출하고 채점이 끝날 때까지 결과를 물어보는(폴링) 훅
      ResultPanel.tsx     채점 결과 상자. 채점 대기가 10초를 넘기면 워커를 확인해 보라는 안내도 띄운다
      SubmissionHistory.tsx  내 제출 목록
      labels.ts           판정 이름("맞았습니다" 등), 색, 시각 표시
    pages/
      LoginPage.tsx       /login
      ProblemListPage.tsx /problems
      ProblemDetailPage.tsx  /problems/:slug. 왼쪽 본문(마크다운), 오른쪽 편집기
      NotFoundPage.tsx    없는 주소
```

## 알아 둘 점

- 로그인하면 `{token, expiresAt, user}`를 sessionStorage의 `coding-battle.auth`에 저장한다. sessionStorage는 탭마다 따로 있고 새로고침해도 남는다. 그래서 탭 두 개에 서로 다른 닉네임으로 로그인해 혼자 대결할 수 있다. 탭을 닫으면 로그인 정보도 사라진다. (localStorage는 모든 탭이 함께 써서, 새로고침한 탭이 다른 탭에서 마지막에 로그인한 닉네임으로 바뀌므로 쓰지 않았다.)
- `expiresAt`이 지난 토큰은 로그인하지 않은 것으로 본다.
- API는 `Authorization: Bearer <token>` 헤더로 부른다. 서버가 401을 돌려주면(토큰 만료, DB를 지워 사용자가 없어짐 등) 로그인 정보를 지우고, `RequireAuth`가 `/login?expired=1`로 보낸다. 다시 로그인하면 보던 화면으로 돌아간다. 로그인 요청 자체의 실패는 로그인 화면에 그대로 보여 준다.
- 에러 응답은 problem+json이고 `detail`을 화면에 그대로 보여 준다. api 서버가 꺼져 있으면 Vite가 본문 없는 502를 돌려주므로 "api 서버에 연결할 수 없어요. api 서버가 켜져 있는지 확인해 주세요."라고 나온다.
- 개발 모드에서는 React StrictMode가 effect를 두 번 실행한다. 그래서 화면을 처음 열 때 같은 GET 요청이 두 번 나갈 수 있다(첫 번째는 바로 취소된다). api 서버 로그에 두 번 찍혀도 버그가 아니다.

## 코드 편집기 (1단계)

- 편집기는 VS Code의 편집기인 Monaco다. `@monaco-editor/react`는 따로 설정하지 않으면 Monaco를 인터넷의 CDN에서 받아 오는데, 이 앱은 인터넷 없이도 돌아가야 한다. 그래서 npm으로 설치한 `monaco-editor`를 Vite가 앱과 함께 묶고, `loader.config({ monaco })`로 그것을 쓰게 했다(`src/editor/CodeEditor.tsx`). 편집기 기능 전체와 Java 문법 색칠만 넣었다.
- 단어 자동 완성 같은 계산은 Web Worker에서 돈다. `import EditorWorker from 'monaco-editor/editor/editor.worker?worker'`처럼 `?worker`를 붙이면 Vite가 워커 파일(`dist/assets/editor.worker-*.js`)을 따로 만들어 준다.
- Monaco는 빌드하면 4MB쯤(gzip 1MB) 된다. 그래서 문제 화면에 처음 들어갈 때 `lazy()`로 따로 받고, 로그인과 문제 목록 화면은 받지 않는다. 이 청크 때문에 `vite.config.ts`의 `chunkSizeWarningLimit`을 올려 두었다.
- 편집기 청크를 받지 못하면(예: 화면을 열어 둔 채 `npm run build`를 다시 해서 파일 이름이 바뀌었다) 편집기 자리에 "편집기를 불러오지 못했어요. 새로고침해 주세요."를 보여 준다. `lazy()`가 던진 에러를 그대로 두면 React가 앱 전체를 지워 빈 화면이 된다.
- 정말 인터넷 없이 도는지 보려면 `npm run build` 뒤 `npm run preview`로 띄우고, 개발자 도구 Network 탭에서 문제 화면의 요청이 모두 `localhost`인지 본다. `dist/`에서 `cdn.jsdelivr.net`을 찾으면 한 군데 나오는데, `@monaco-editor/loader`에 들어 있는 기본 주소일 뿐이다. `loader.config({ monaco })`를 하면 그 주소로는 요청하지 않는다.
- 편집기 색은 운영체제의 밝은/어두운 테마를 따른다(`vs`, `vs-dark`).
- Monaco 안의 글자(오른쪽 클릭 메뉴, 찾기 창, 화면 읽기 프로그램 안내 등)는 `monaco-editor/nls/lang/ko`를 다른 Monaco 모듈보다 먼저 불러와 한국어로 보여 준다.
- 오른쪽 클릭 메뉴는 편집기(`.monaco-editor`) 바깥의 Shadow DOM에 그려진다. Monaco는 테마 색(CSS 변수)을 `.monaco-editor`와 `.monaco-component`에만 정해 두므로, 편집기를 담은 div에 `monaco-component` class를 붙여야 메뉴 배경이 투명해지지 않는다.
- 편집기 안에서 Tab 키는 들여쓰기다. 키보드로 편집기를 빠져나가려면 Ctrl+M(맥은 Ctrl+Shift+M)을 누른다. 그러면 Tab 키가 들여쓰기 대신 포커스를 옮기고, 한 번 더 누르면 돌아온다.
- 쓰던 코드(초안)는 고칠 때마다 localStorage의 `coding-battle.draft.<닉네임>.<slug>`에 저장한다. 그래서 새로고침하거나 다른 화면에 갔다 와도 남는다. localStorage는 모든 탭이 함께 쓰는데 로그인은 탭마다 따로라서, 닉네임별로 나눠 두어야 탭 두 개에 다른 닉네임으로 로그인했을 때 서로의 초안을 덮어쓰지 않는다. 같은 닉네임으로 같은 문제를 두 탭에서 고치면 마지막에 고친 쪽이 남는다. 초안이 없으면 `BufferedReader`를 만들어 둔 `Main` 클래스로 시작한다.
- 마지막으로 제출했거나 내 제출에서 불러온 코드도 `coding-battle.saved.<닉네임>.<slug>`에 적어 둔다. 내 제출의 코드를 불러올 때 "편집기에 제출하지 않은 코드가 있는지" 판단하는 기준이다(아래 "제출과 채점 결과").

## 제출과 채점 결과 (1단계)

- 제출 버튼을 누르면 `POST /api/submissions`를 보낸다. 서버는 저장만 하고 바로 `202 {id, status: "PENDING"}`로 답하고, 채점은 뒤에서 1~10초쯤 걸린다.
- 그다음 `GET /api/submissions/{id}`로 1초마다 결과를 물어본다(폴링). 상태는 `PENDING`(채점 대기 중) → `JUDGING`(채점 중) → `DONE` 순서다. 응답을 받은 뒤 1초를 기다려 다음 요청을 보내므로(setTimeout), 서버가 느려도 요청이 겹치지 않는다. 결과를 기다리는 동안에는 제출 버튼이 눌리지 않는다. 버튼은 `disabled` 대신 `aria-disabled`로 막는다. 포커스가 있는 버튼이 `disabled`가 되면 포커스가 페이지 맨 앞(body)으로 튀어, 키보드로 제출할 때마다 제자리를 잃기 때문이다.
- 폴링은 `useJudge.ts`의 effect 안에서 돈다. 화면을 떠나거나(언마운트) 다른 문제로 가면 effect 정리 함수가 진행 중인 요청을 취소하고(AbortController) 타이머를 멈춘다. 문제 화면은 `<ProblemWorkspace key={slug}>`로 그려서 문제가 바뀌면 편집기, 초안, 채점 상태가 모두 새로 시작한다.
- 결과를 물어보다 에러가 나면 폴링을 멈추고 에러 문구와 "결과 다시 확인" 버튼을 보여 준다. 401이면 다른 화면처럼 로그인 화면으로 간다.
- 결과 상자는 `role="status"`, `aria-live="polite"`라서 "채점 중…", "7번 테스트에서 틀렸습니다"처럼 상태가 바뀔 때마다 화면 읽기 프로그램이 읽어 준다. 컴파일 에러처럼 긴 설명은 이 영역 밖의 `<pre>`에 보여 준다. javac의 출력은 `^` 표시가 어긋나지 않게 줄을 바꾸지 않고(넘치면 상자 안에서 가로로 스크롤), 한 줄짜리 안내(예: "package 선언을 지워 주세요…")는 상자 폭에 맞춰 줄을 바꾼다. 맞았으면 초록, 틀렸으면 빨강, 채점 오류(SYSTEM_ERROR)는 내 코드 탓이 아니므로 주황이다.
- 실패한 테스트 이름은 "07"처럼 오지만 화면에는 "7번 테스트"로 보여 준다. 실행 시간은 돌린 테스트 중 가장 오래 걸린 것이다.
- 내 제출 목록(`GET /api/submissions?problemSlug=`)은 이 문제에 낸 최근 20개를 새것부터 보여 준다. 채점이 하나 끝날 때마다 다시 불러온다(`useApi`의 `refreshKey`).
- 채점 중에 새로고침하거나 다른 화면에 갔다 와도, 목록 맨 위의 제출이 아직 채점 중이면 그 결과를 이어서 기다린다.
- 목록의 항목을 누르면 그 제출의 코드를 편집기로 불러온다. 편집기에 아직 제출하지 않은 수정이 있으면(비어 있지 않고, 처음 코드도 아니고, 마지막으로 제출하거나 불러온 코드와도 다르면) 바꾸기 전에 confirm 창으로 묻는다. 마지막으로 제출하거나 불러온 코드는 localStorage에 적어 두므로(`coding-battle.saved.<닉네임>.<slug>`) 새로고침하거나 다른 화면에 다녀와도 기억한다. 불러온 뒤에도 편집기에서 Ctrl+Z(맥은 Cmd+Z)로 되돌릴 수 있다.
- 불러온 제출이 채점이 끝난 것이면 그 결과(컴파일 에러 내용 등)도 결과 상자에 다시 보여 준다. 새로고침하면 결과 상자가 비므로, 지난 제출의 에러 내용은 이렇게 다시 본다. 지금 낸 제출의 결과가 아직 안 나왔으면(채점하는 중이거나, 결과를 물어보다 실패해 "결과 다시 확인" 버튼이 떠 있으면) 결과 상자는 그대로 둔다. 덮어쓰면 그 제출의 결과를 다시 물어볼 버튼이 사라지고, 그 제출은 채점이 끝나야 목록에 나오므로 결과를 볼 길이 없어진다.

## 큐로 채점 (2단계)

- 2단계부터 채점은 api가 아니라 채점 워커(judge-worker)가 한다. api는 제출을 저장하고 채점 요청을 RabbitMQ 큐로 보낼 뿐이고(아웃박스를 거친다. 자세한 흐름은 루트 README), 워커가 큐에서 요청을 꺼내 채점한 결과를 다른 큐로 돌려보내면 api가 그 결과를 DB에 반영한다. 화면은 1단계와 똑같이 `GET /api/submissions/{id}`를 1초마다 물어본다. 화면 코드는 큐가 있는지 모른다.
- 그래서 워커를 켜지 않으면 제출이 "채점 대기 중"(PENDING)에서 움직이지 않는다. 에러가 아니라 요청이 큐에서 차례를 기다리는 것이다. 나중에 워커를 켜면 쌓인 요청을 차례로 채점하고, 화면은 그동안에도 계속 물어보고 있었으므로 다시 제출하거나 새로고침하지 않아도 결과가 나온다.
- 채점 대기가 10초를 넘기면 결과 상자의 "채점 대기 중…" 아래에 "채점 워커(judge-worker)가 켜져 있는지 확인해 주세요. 워커를 켜면 다시 제출하지 않아도 여기에 결과가 나와요."라는 안내가 나온다(`ResultPanel.tsx`의 `WorkerHint`). 상태가 바뀌면(채점 중, 결과, 에러) 사라진다. 워커가 켜져 있으면 보통 1~2초 안에 "채점 중"으로 넘어가지만 앞에 다른 제출이 밀려 있어도 늦어질 수 있어서, "꺼져 있다"고 단정하지 않고 확인해 보라고만 한다.
- 10초는 이 화면이 그 제출을 기다리기 시작한 때부터 잰다(`setTimeout`). 응답에 든 제출 시각(`submittedAt`)으로 재지 않는 것은, 그 값은 서버의 시계로 찍은 것이라 이 컴퓨터의 시계와 빼면 두 시계가 어긋난 만큼 틀리기 때문이다. 새로고침해서 이어서 기다릴 때도 그때부터 다시 10초를 잰다.
- 결과 상자는 aria-live 영역이라 내용이 바뀔 때마다 화면 읽기 프로그램이 읽는다. 그래서 안내는 나타날 때 한 번만 읽히도록 바뀌지 않는 문장으로 두었다. 폴링할 때마다 상태를 새로 넣어(setState) 결과 상자를 다시 그리지만, 글자가 같으면 React가 DOM을 바꾸지 않으므로 다시 읽지 않는다. "12초째 기다리는 중"처럼 매초 바뀌는 글자를 넣었다면 매초 읽었을 것이다.
- 워커가 켜져 있는데도 안내가 뜨면 RabbitMQ가 떠 있는지(`docker compose ps`)와 api, 워커의 로그를 본다. api가 요청을 큐로 보내지 못해도 화면에서는 똑같이 "채점 대기 중"으로 보인다. 큐를 지웠거나 비워서 요청이 사라졌다면 api를 다시 켠다. api는 뜰 때 끝나지 않은 제출의 채점 요청을 다시 보낸다(루트 README).
- 채점하던 워커를 `kill -9`로 끄면 제출은 "채점 중"(JUDGING)에 머물고, 이때는 안내가 나오지 않는다. 채점은 정상일 때도 10초 가까이 걸릴 수 있어서(테스트가 많거나 시간 초과가 나는 코드) 화면만 보고는 워커가 죽었는지 가를 수 없기 때문이다. 워커를 다시 켜면 RabbitMQ가 ack를 받지 못한 그 요청을 다시 배달해 처음부터 채점한다. 같은 요청을 세 번 배달해도 끝내지 못하면 "채점 오류"(SYSTEM_ERROR)로 끝난다.
