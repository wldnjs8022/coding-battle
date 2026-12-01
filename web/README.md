# web

코테 대결의 웹 화면이다. React + TypeScript + Vite로 만들었다.
0단계에는 닉네임 로그인, 문제 목록, 문제 보기만 있다.

## 실행

Node 22.12 이상이 필요하다(Node 24로 확인했다). api 서버가 8080에서 떠 있어야 한다.
프로젝트 루트에서:

```bash
docker compose up -d mysql
./gradlew :api:bootRun
```

그다음 이 폴더(web/)에서:

```bash
npm install   # 처음 한 번
npm run dev
```

브라우저에서 http://localhost:5173 을 연다. 닉네임을 넣으면 바로 들어가진다(처음 보는 닉네임이면 새로 만들어진다).

브라우저는 5173에만 요청하고, 개발 서버가 `/api`로 시작하는 요청을 http://localhost:8080 으로 넘겨 준다
(`vite.config.ts`의 `proxy`). 그래서 api 서버에 CORS 설정이 필요 없다. `/ws`도 같은 방식으로 넘겨 주는데, 3단계(WebSocket)부터 쓴다.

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
  vite.config.ts          개발 서버 포트, /api와 /ws 프록시
  .oxlintrc.json          lint 규칙
  public/favicon.svg
  src/
    main.tsx              시작점. 라우터를 붙이고 App을 그린다
    App.tsx               주소별로 보여 줄 화면 (라우트 표)
    index.css             모든 스타일. 맨 위에 색 변수와 어두운 테마
    api/
      types.ts            서버 계약의 요청, 응답 타입
      client.ts           fetch 래퍼(apiFetch), ApiError, login()
      useApi.ts           GET 요청 훅. loading / error / success 상태를 돌려준다
    auth/
      authStore.ts        로그인 상태. 탭마다 sessionStorage에 저장하고 바뀌면 화면을 다시 그린다
      RequireAuth.tsx     로그인한 사람만 들여보내는 컴포넌트
    components/
      Layout.tsx          헤더(앱 이름, 닉네임, 로그아웃) + 본문
      ProblemLimits.tsx   "시간 제한 2초 · 메모리 제한 256MB"
    pages/
      LoginPage.tsx       /login
      ProblemListPage.tsx /problems
      ProblemDetailPage.tsx  /problems/:slug (본문은 마크다운으로 그린다)
      NotFoundPage.tsx    없는 주소
```

## 알아 둘 점

- 로그인하면 `{token, expiresAt, user}`를 sessionStorage의 `coding-battle.auth`에 저장한다. sessionStorage는 탭마다 따로 있고 새로고침해도 남는다. 그래서 탭 두 개에 서로 다른 닉네임으로 로그인해 혼자 대결할 수 있다. 탭을 닫으면 로그인 정보도 사라진다. (localStorage는 모든 탭이 함께 써서, 새로고침한 탭이 다른 탭에서 마지막에 로그인한 닉네임으로 바뀌므로 쓰지 않았다.)
- `expiresAt`이 지난 토큰은 로그인하지 않은 것으로 본다.
- API는 `Authorization: Bearer <token>` 헤더로 부른다. 서버가 401을 돌려주면(토큰 만료, DB를 지워 사용자가 없어짐 등) 로그인 정보를 지우고, `RequireAuth`가 `/login?expired=1`로 보낸다. 다시 로그인하면 보던 화면으로 돌아간다. 로그인 요청 자체의 실패는 로그인 화면에 그대로 보여 준다.
- 에러 응답은 problem+json이고 `detail`을 화면에 그대로 보여 준다. api 서버가 꺼져 있으면 Vite가 본문 없는 502를 돌려주므로 "api 서버에 연결할 수 없어요. api 서버가 켜져 있는지 확인해 주세요."라고 나온다.
- 개발 모드에서는 React StrictMode가 effect를 두 번 실행한다. 그래서 화면을 처음 열 때 같은 GET 요청이 두 번 나갈 수 있다(첫 번째는 바로 취소된다). api 서버 로그에 두 번 찍혀도 버그가 아니다.
