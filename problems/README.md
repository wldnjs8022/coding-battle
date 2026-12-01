# problems

문제 하나가 폴더 하나다. 폴더 이름(slug)이 URL과 DB에서 문제를 가리키는 키가 된다.

```
problems/{slug}/
  problem.md        맨 위 '---' 사이에 title, timeLimitMs, memoryMb. 그 아래는 본문(마크다운)
  hints.md          "## " 제목마다 힌트 하나 (1단계, 2단계)
  tests/01.in       입력. 01, 02는 본문의 예제 1, 2와 같다
  tests/01.out      기대 출력
  solution/Main.java   정답 풀이 (채점 테스트에서 AC가 나와야 하는 코드)
  solution/Brute.java  느리지만 확실한 풀이. 테스트 데이터를 교차 검증하는 데 쓴다
  gen/Gen.java         입력 파일을 다시 만드는 생성기
```

- 이름이 `_`나 `.`로 시작하는 폴더는 건너뛴다. 새 문제는 `_template`을 복사해서 시작한다.
- api는 시작할 때 이 폴더를 읽어 DB의 `problems` 테이블(제목, 본문, 시간·메모리 제한)에 반영한다. 문제 목록과 문제 화면은 이 DB 사본을 보여 준다.
- 1단계에서는 api가 채점할 때마다 이 폴더에서 problem.md의 제한과 tests/를 다시 읽는다. 그래서 api가 떠 있는 동안 테스트나 제한을 고치면 다음 채점부터 바로 쓰이지만, 화면의 제목·본문·제한은 api를 다시 띄워야 바뀐다. 새로 추가한 문제도 api를 다시 띄워야 보이고 제출할 수 있다. 2단계부터는 워커가 같은 폴더에서 테스트케이스를 읽는다.
- 형식 검사: `./gradlew :common:checkProblems`
