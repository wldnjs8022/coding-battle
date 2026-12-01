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
- api는 시작할 때 이 폴더를 읽어 DB의 `problems` 테이블에 반영한다. 워커는 2단계부터 같은 폴더에서 테스트케이스를 읽는다.
- 형식 검사: `./gradlew :common:checkProblems`
