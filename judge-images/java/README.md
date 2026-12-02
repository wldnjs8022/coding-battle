# judge-images/java

제출한 Java 코드를 컴파일하고 실행하는 채점 컨테이너 이미지 `coding-battle/judge-java:1`이다.
컨테이너를 띄우고 결과를 판정하는 쪽(호스트)은 `judge-core`의 `DockerJudge`다. 채점 워커(judge-worker)가 큐에서 받은
제출마다 이것을 부른다.

```bash
./gradlew :judge-core:buildJudgeImage   # 이미지 만들기. :judge-core:test 전에는 저절로 실행된다
```

`runner/JudgeRunner.java`를 고쳤다면 이미지를 다시 만들어야 한다. 이미지가 옛 버전이면 채점 결과가
SYSTEM_ERROR("채점 이미지가 이 채점기와 맞지 않아요")가 된다. 아래 "프로토콜"의 버전 확인 참고.

## 이미지에 든 것

| 위치 | 내용 |
| --- | --- |
| `eclipse-temurin:21-jdk` | 바탕 이미지. Ubuntu와 JDK 21(`javac`, `java`), `setpriv`·`choom`·`ipcmk`(util-linux), `nice`(coreutils). `LANG=en_US.UTF-8`이라 출력은 UTF-8이다. perl과 binutils(`as`, `ld`)도 들어 있어서 제출 코드도 쓸 수 있다(아래 "네이티브 코드") |
| `/opt/judge-runner/classes` | runner(`runner/JudgeRunner.java`). 이미지를 만들 때 한 번 컴파일해 둔다 |
| `WORKDIR /tmp`, `USER` 없음 | runner는 root로 돈다. 다만 특권은 셋만 남긴다. 제출 코드는 runner가 nobody(65534)로 바꿔서 띄운다. 아래 "runner와 제출 코드를 떼어 놓는 방법" 참고 |

## 채점 한 번의 흐름

```
호스트(DockerJudge)                         컨테이너(runner, root)
 1. docker create (제한을 건 컨테이너)
 2. docker start -a -i  ◀── stdout: 'H' ──  runner가 떴다(프로토콜 버전)
    버전이 맞을 때만 ──── stdin: 요청 ──▶  소스와 입력을 /tmp/judge에 푼다
                                            javac로 컴파일한다(root)
                        ◀── stdout: 'C' ──  컴파일 결과
                                            테스트마다 새 JVM을 nobody로 실행한다
                        ◀── stdout: 'S' ──  01번 시작
                        ◀── stdout: 'F' ──  01번 결과(종료 코드, 시간, 출력)
 3. 기대 출력과 비교한다
    ... 처음 실패한 테스트에서 판정을 끝내고 docker rm -f
    ... 모두 맞으면 runner가 'D'를 보내고 스스로 끝난다(--rm이 컨테이너를 지운다)
```

기대 출력(`.out`)은 컨테이너에 들어가지 않는다. 출력이 맞았는지는 호스트가 비교한다. 그래서 제출 코드가 파일
시스템을 다 뒤져도 정답 파일을 찾을 수 없다(`MaliciousSubmissionJudgeTest`가 직접 뒤져 본다).

`docker run` 한 번 대신 `docker create`와 `docker start`로 나눈 이유: `docker run`은 컨테이너를 만들고 시작하는 일을
한 번에 한다. 시작하자마자 채점을 멈추면 그 순간 컨테이너가 벌써 만들어졌는지 알 수 없고, 이때 보낸 `docker rm -f`는
아무것도 지우지 못한 채 컨테이너가 뒤늦게 만들어져 혼자 돌 수 있다. 처음에 `docker run`으로 짰을 때
`hostDeadlineBeforeAnyTestRunsIsSystemError` 테스트(시작하자마자 제한 시간이 지나게 만든다)에서 실제로 그랬다.
`docker rm -f`가 헛돌고, 컨테이너는 그 뒤에 만들어져 채점을 끝까지 마쳤다. `docker create`가 성공했다면
컨테이너는 그 이름으로 반드시 있으니, 무슨 일이 있어도 `docker rm -f judge-<uuid>`로 지울 수 있다.
시간은 30~50ms쯤 더 든다.

다만 `docker create` 자체가 신호에 끊기면(Ctrl+C처럼 워커를 끄는 신호는 docker 명령에도 간다) 비슷한 일이
아직 남는다. 데몬이 `docker rm -f`보다 늦게 만들기를 마치면 시작하지 않은 컨테이너(Created)가 드물게 남을 수 있다.
이 컨테이너는 아무것도 실행하지 않는다. 아래 "직접 확인하기"의 명령으로 지운다.

## 프로토콜

숫자는 모두 빅 엔디언(Java `DataOutputStream`)이다. "블록"은 길이(int) 뒤에 그만큼의 바이트가 오는 것이다.
호스트 쪽 구현은 `judge-core`의 `RunnerProtocol`이고, 두 쪽의 상수는 값이 같아야 한다.

runner는 뜨자마자 `H`로 프로토콜 버전을 알린다. 호스트는 버전이 맞을 때만 요청을 보낸다. runner의 동작을 바꾸면
`VERSION`을 올린다. 지금은 3이다. 옛 이미지에 요청을 보내면 위험하다.

- 1은 제출 코드를 runner와 같은 사용자로 실행하던 버전이다. 지금 호스트는 `--user 0:0`으로 컨테이너를 만들기
  때문에, 버전 1의 runner가 요청을 받으면 제출 코드를 root로 실행하게 된다.
- 2는 첫 스레드만 끝낸 프로세스를 남겨 두던 버전이다. 그런 프로세스로 시간 제한을 피할 수 있다(아래 "남은 프로세스 정리").

그래서 버전이 다르면 요청을 한 바이트도 보내지 않고 SYSTEM_ERROR로 끝낸다(`JudgeSessionTest`). `runner/`를 고친 뒤
이미지를 다시 만들지 않으면 이렇게 알려 준다.

### runner → 호스트 (stdout)

기록마다 맨 앞에 종류를 나타내는 한 바이트(ASCII 글자)가 온다.

| 종류 | 이어지는 값 | 뜻 |
| --- | --- | --- |
| `H` | int `0x4A554447`, int 버전 | runner가 떴다. 요청을 읽기 전에 보낸다 |
| `C` | byte 결과, 블록 javac 출력 | 컴파일이 끝났다. 결과 0 성공, 1 컴파일 오류, 2 시간 초과, 3 package 선언, 4 Main 클래스 없음 |
| `S` | int 테스트 번호(0부터) | 테스트 하나를 시작한다. 컨테이너가 갑자기 끝나면 어느 테스트였는지 이것으로 안다 |
| `F` | int 번호, int 종료 코드, int 걸린 시간(ms), bool 시간 초과, bool 출력 초과, bool OOM으로 죽음, 블록 stdout, 블록 stderr의 끝부분 | 테스트 하나의 실행 결과. 판정은 하지 않고 사실만 보낸다 |
| `D` | 없음 | 모두 끝났다 |
| `X` | 블록 메시지 | runner 자체가 실패했다(호스트는 SYSTEM_ERROR) |

컴파일에 실패하면 `C` 다음에 바로 `D`가 온다. runner는 실패한 테스트가 나와도 멈추지 않는다. 멈추게 하는 것은
호스트다(처음 실패한 테스트에서 컨테이너를 없앤다).

### 호스트 → runner (stdin), `H`를 받은 뒤

| 순서 | 형식 | 내용 |
| --- | --- | --- |
| 1 | int | `0x4A554447` ("JUDG") |
| 2 | int | 버전 `3` |
| 3 | int | 컴파일 제한(ms). 지금은 10000 |
| 4 | int | 테스트 하나의 실행 제한(ms) = 문제의 `timeLimitMs` |
| 5 | int | 제출 코드 JVM의 힙(MB) = `memoryMb - 64` (최소 16) |
| 6 | int | 테스트마다 남길 stderr 끝부분의 크기(64KB) |
| 7 | 블록 | 소스 코드(UTF-8, 최대 1MB) |
| 8 | int | 테스트 개수 |
| 9 | 테스트마다 int, 블록 | stdout 최대 바이트, 입력 파일 내용 |

stdout 최대 바이트는 `max(2 × 기대 출력 크기 + 64KB, 1MB)`다. 이보다 많이 출력하면 runner가 그 자리에서 프로세스를
끝내고, 판정은 WA("출력이 너무 많아요.")가 된다. 기대 출력의 크기만 보내고 내용은 보내지 않는다.

stderr는 앞이 아니라 **끝부분**을 남긴다. 프로그램이 왜 끝났는지 알려 주는 줄(잡히지 않은 예외, 메모리 부족으로
끝날 때 JVM이 찍는 줄)은 맨 끝에 나오기 때문이다. 앞부분만 남기면 디버그 출력을 많이 찍은 뒤 힙이 모자란 코드가
MLE가 아니라 RE로 판정된다. 64KB면 깊은 재귀의 `StackOverflowError` 스택 트레이스(1024줄, 약 30KB)도 첫 줄까지
들어온다. 판정에 쓰는 줄이 여럿이면 호스트는 마지막 것을 고른다(`TestCaseJudge`).

## 컨테이너 안의 파일

모두 runner(root)가 만든다. 제출 코드(nobody)는 아래 "nobody" 열만큼만 할 수 있다.

```
경로                          nobody     내용
/tmp                          읽기       tmpfs. mode=755라 nobody는 여기에 아무것도 만들 수 없다
/tmp/judge/src/Main.java      읽기       제출 코드
/tmp/judge/classes/           읽기       javac 결과. 여기에 Main.class가 없으면 CE(package 선언이 있으면 하위 폴더에 생긴다)
/tmp/judge/inputs/0.in ...    열 수 없음  테스트 입력(0부터 센다, 폴더 권한 rwx------). 기대 출력은 없다
/tmp/judge/run/               읽기       제출 코드의 작업 폴더. 비어 있고 쓸 수 없다
```

제출 코드는 자기 입력을 파일이 아니라 stdin으로 받는다. runner가 입력 파일을 열어서 넘겨 주므로, 입력 폴더를 열
권한이 없어도 된다.

## docker create 옵션

| 옵션 | 이유 |
| --- | --- |
| `--interactive` | stdin을 열어 두고 요청(소스, 입력)을 보낸다 |
| `--rm` | 컨테이너가 끝나면 Docker가 지운다 |
| `--name judge-<uuid>` | 정리할 때 이 이름으로 찾아 `docker rm -f` 한다 |
| `--pull never` | 이미지가 없을 때 Docker Hub에서 같은 이름의 남의 이미지를 받아 실행하지 않고 바로 실패하게 한다 |
| `--init` | 1번 프로세스로 tini를 넣는다. 부모가 먼저 죽은 프로세스(좀비)를 거둬서, fork bomb 뒤에도 프로세스 번호가 남지 않는다 |
| `--network none` | 네트워크가 없다(루프백만 있다). 소켓을 열면 "Network is unreachable" |
| `--ipc none` | `/dev/shm`(메모리 위의 공유 폴더)을 없앤다 |
| `--sysctl fs.mqueue.queues_max=0` | POSIX 메시지 큐를 하나도 만들 수 없게 한다. `/dev/mqueue`는 누구나 쓸 수 있는 폴더라서, 그대로 두면 제출 코드가 큐 이름에 데이터를 담아 다음 테스트로 넘길 수 있다 |
| `--sysctl kernel.shmmni=0`, `--sysctl kernel.msgmni=0`, `--sysctl "kernel.sem=0 0 0 0"` | SysV IPC 객체(공유 메모리, 메시지 큐, 세마포어)를 하나도 만들 수 없게 한다. `--ipc none`은 `/dev/shm`만 없앨 뿐, 컨테이너는 기본 한도(공유 메모리 4096개, 메시지 큐 32000개 등)를 가진 IPC 네임스페이스를 따로 받는다. 이 객체는 만든 프로세스가 끝나도 남고(`kernel.shm_rmid_forced=0`), 이미지에 든 `ipcmk`나 perl의 `shmget`으로 순수 Java 제출도 만들 수 있다. 그대로 두면 객체의 크기나 내용에 값을 담아 다음 테스트로 넘길 수 있다. IPC 네임스페이스가 컨테이너마다 따로라서 Docker가 이 값을 받아 준다 |
| `--read-only` | 루트 파일 시스템에 쓸 수 없다. 쓰면 "Read-only file system" |
| `--tmpfs /tmp:rw,nosuid,nodev,noexec,size=<입력 + 64>m,mode=755` | runner가 입력 파일과 컴파일 결과를 두는 곳. `mode=755`라 root(runner)만 쓸 수 있다(기본값 1777이면 누구나 쓴다). `noexec`라 여기에 쓴 실행 파일은 실행되지 않는다. 메모리 위에 있으므로 크기를 정해 둔다 |
| `--memory`, `--memory-swap` (같은 값) | 컨테이너 전체 메모리 상한. 둘이 같으면 스왑을 못 쓴다. 값은 아래 "메모리" 참고 |
| `--cpus 1` | CPU 한 개 분량만 쓴다. 다른 채점이나 서버를 느리게 만들지 않는다 |
| `--pids-limit 64` | 프로세스와 스레드 수 상한(스레드도 하나로 센다). 평소에는 tini 1 + runner JVM 약 16 + 제출 코드 JVM 약 13, 모두 30개쯤 쓴다(측정값). 64면 제출 코드가 스레드를 30개 남짓 더 만들 수 있다. 128로 두면 fork bomb이 JVM을 여섯 개쯤 띄워 메모리를 거의 다 채우고, 커널이 프로세스를 죽이는 대신 코드 페이지를 버렸다 다시 읽느라 컨테이너가 수 초 동안 멈췄다(5번에 1번꼴로 13초). 64에서는 JVM 두 개쯤에서 막혀 10번 모두 2.6초 안에 끝났다 |
| `--user 0:0` | runner(와 tini)는 root로 돈다. 제출 코드와 다른 사용자여야 제출 코드가 runner를 건드리지 못한다 |
| `--cap-drop ALL`, `--cap-add SETUID`, `--cap-add SETGID`, `--cap-add KILL` | 리눅스 특권(capabilities)을 모두 빼고 셋만 남긴다. SETUID·SETGID는 제출 코드를 nobody로 바꿔 띄우는 데, KILL은 다른 사용자(nobody)가 된 제출 코드의 프로세스를 끝내는 데 쓴다. 제출 코드는 nobody가 되는 순간 이 셋도 잃는다 |
| `--security-opt no-new-privileges` | setuid 프로그램 등으로 권한을 새로 얻지 못한다. 제출 코드가 특권을 되찾을 길을 막는다 |
| `--log-driver none` | 출력은 attach로 받으므로, Docker가 같은 내용을 디스크 로그로 또 쓰지 않게 한다 |

## 제출 코드를 실행하는 명령

```
setpriv --reuid=65534 --regid=65534 --clear-groups -- choom -n 1000 -- nice -n 19 \
  java -Xmx<memoryMb - 64>m -Xss16m -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError -XX:+DisplayVMOutputToStderr -XX:-UsePerfData \
  -cp /tmp/judge/classes Main
```

앞의 세 프로그램은 설정을 하나 바꾸고 다음 프로그램으로 자기 자신을 바꾼다(exec). 그래서 프로세스는 하나이고,
마지막에는 `java`가 된다.

| 부분 | 이유 |
| --- | --- |
| `setpriv --reuid=65534 --regid=65534 --clear-groups` | 사용자와 그룹을 root에서 nobody로 바꾼다. 이때 특권도 모두 사라지고, `no-new-privileges` 때문에 되찾을 수 없다 |
| `choom -n 1000` | OOM 점수를 가장 높게 둔다. 메모리가 모자라 커널(OOM killer)이 하나를 골라 죽여야 할 때 runner 대신 제출 코드 쪽이 죽는다. 점수를 올리는 것은 nobody도 할 수 있다 |
| `nice -n 19` | 제출 코드(와 그 코드가 띄우는 모든 프로세스)의 CPU 우선순위를 가장 낮춘다. CPU가 한 개뿐이라, fork bomb이 프로세스를 잔뜩 띄우면 runner가 CPU를 못 받아 시간 제한을 제때 걸지 못한다. 제출 코드 혼자 돌 때는 어차피 CPU를 다 쓰므로 실행 시간은 그대로다(정답 풀이 시간이 바꾸기 전과 같았다) |
| `-Xmx<memoryMb - 64>m` | 힙 상한. 64MB는 힙 밖에서 JVM이 쓰는 몫(메타스페이스, JIT 코드, 스레드 스택)이다 |
| `-Xss16m` | 스레드 스택 크기. JVM 기본값으로는 재귀 약 3만 번에서 `StackOverflowError`가 나서, DFS처럼 재귀가 깊은 풀이를 위해 16MB(약 26만 번)로 키운다(인자 둘인 재귀로 잰 값). 더 키우지 않는 이유: 무한 재귀가 스택을 다 채우면 예외가 수십만 프레임을 거슬러 올라가는 동안 JIT 쪽 메모리가 크게 는다. 16MB에서는 JVM 전체가 약 145MB로 일정했지만 32MB는 137~247MB, 64MB는 최대 459MB로 들쭉날쭉해서 같은 코드가 RE와 MLE를 오갔다 |
| `-XX:+UseSerialGC` | GC 스레드를 따로 만들지 않는 가장 단순한 GC. CPU 한 개에서는 이것으로 충분하다 |
| `-XX:+ExitOnOutOfMemoryError` | 힙이 모자라면 `catch`로 버티지 못하고 바로 끝난다(종료 코드 3). 그래서 MLE를 확실히 판정할 수 있다 |
| `-XX:+DisplayVMOutputToStderr` | JVM의 메시지(위의 "Terminating due to java.lang.OutOfMemoryError ...")는 원래 stdout으로 나온다. 제출 코드의 출력에 섞여 오답이 되지 않게 stderr로 보낸다 |
| `-XX:-UsePerfData` | nobody는 `/tmp`에 쓸 수 없으니 JVM 성능 통계 파일(`/tmp/hsperfdata_*`)도 만들지 않는다 |

테스트마다 새 JVM을 띄운다. 시간은 JVM을 띄우는 시간까지 포함한 벽시계 시간이다. 호스트는 runner의 "시간 초과"
표시뿐 아니라 잰 시간도 본다. 잰 시간이 제한보다 길면 표시가 없어도 TLE다.

### 남은 프로세스 정리

테스트가 끝날 때마다(제출 코드가 스스로 끝났든 시간이 넘었든) runner가 컨테이너 안의 다른 프로세스를 모두(runner와
tini만 빼고) SIGKILL로 끝낸다. 제출 코드가 띄운 자식, 손자 프로세스까지 한 번에 정리되므로, 남겨 둔 프로세스가
시간을 잰 뒤에 답을 쓰거나 다음 테스트까지 살아남을 수 없다. 그 뒤에야 테스트의 출력을 마저 읽는다.

프로세스가 아직 살아 있는지는 스레드마다 본다. `/proc/<pid>/stat`에 나오는 상태는 프로세스 전체가 아니라 첫
스레드(스레드 그룹 리더)의 것이라서, 첫 스레드만 끝내고 다른 스레드로 계속 도는 프로세스도 좀비(`Z`)로 보인다.
runner 버전 2는 `/proc/<pid>/stat`만 보고 이런 프로세스를 이미 끝난 것으로 여겨 남겨 두었다. 그러자 네이티브 코드로
만든 "좀비 리더" 도우미(아래 "네이티브 코드")를 띄운 제출이 이런 일을 해냈다(`MaliciousSubmissionJudgeTest`).

- 시간 제한 피하기: 제출 코드는 도우미만 띄우고 곧바로 끝나서 실행 시간이 0.5초쯤으로 재진다. 도우미는 테스트의
  stdout을 물려받은 채 느린 풀이로 바뀌어 답을 쓰고, runner는 stdout이 닫힐 때까지 읽으므로 그 답을 받는다. 2초 제한
  문제에서 2.2초 걸리는 풀이가 이렇게 AC를 받았다.
- 다음 테스트까지 살아남기: 입출력을 `/dev/null`로 돌린 도우미는 다음 테스트에서도 살아 있었다. 살아남은 프로세스는
  다음 테스트에 무엇이든 넘길 수 있다.

지금은 `/proc/<pid>/task/*/stat`을 모두 보고, 끝나지 않은 스레드가 하나라도 있으면 살아 있다고 보아 SIGKILL을
보낸다. SIGKILL은 프로세스의 모든 스레드를 함께 끝낸다.

javac는 runner와 같은 root로 10초 안에 끝나야 한다(넘으면 CE "컴파일 시간이 너무 오래 걸려요."). javac는 소스를
읽기만 하고 실행하지 않는다(`-proc:none`으로 애너테이션 프로세서도 끈다). root로 돌리는 덕에 클래스 파일이 root
것이 되어, 제출 코드가 클래스 파일을 고쳐 다음 테스트로 무언가 넘길 수 없다.

## 메모리

`--memory = memoryMb + 128 + 입력 크기(MB)`

- 제출 코드 JVM: 힙 `memoryMb - 64` + 힙 밖 약 64MB = 대략 `memoryMb`. 아무것도 안 하는 JVM의 RSS가 약 65MB,
  힙에 180MB를 채우면 약 250MB였다. 무한 재귀로 스택(16MB)을 다 채우면 힙이 거의 비어 있어도 JVM 전체가 약 145MB까지
  늘지만, runner 몫을 빼고 남는 여유 안에 들어서 MLE가 아니라 RE(`StackOverflowError`)로 끝난다.
- runner JVM(`-Xmx64m`): RSS 약 70MB(공유 라이브러리 포함). 128MB에서 이것을 빼고 남는 몫이 여유다.
- 입력 크기: `/tmp`는 메모리 위의 파일 시스템이라 runner가 풀어 놓은 입력 파일도 메모리로 센다. 그래서 더한다.
- javac는 제출 코드보다 먼저 끝나므로 따로 더하지 않는다. 기본 힙(컨테이너 메모리의 1/4)으로 충분하다.

`pair-sum`(memoryMb 256)에서 잰 값: 컨테이너 상한 398MB, 빈 프로그램 실행 중 111MB, 힙 180MB를 채운 프로그램
실행 중 294MB.

메모리 초과는 두 가지로 잡는다.

1. 힙: `OutOfMemoryError: Java heap space` → MLE (메시지에 그 줄이 나온다)
2. 컨테이너: 힙 밖 메모리(다이렉트 버퍼, fork bomb으로 띄운 JVM들 등)로 상한을 넘으면 커널(OOM killer)이
   프로세스를 죽인다. 제출 코드는 `choom`으로 OOM 점수를 1000으로 올려 둬서 runner 대신 제출 코드 쪽이 죽고,
   runner는 `/sys/fs/cgroup/memory.events`의 `oom_kill` 숫자가 늘었는지로 알아챈다 → MLE. 그래도 runner가
   죽으면 컨테이너가 SIGKILL(137)로 끝나고 호스트가 MLE로 판정한다. 제출 코드는 runner에 신호를 보낼 수 없으니
   137은 메모리 부족이다. 다만 사람이 채점 중인 컨테이너를 `docker rm -f`로 지워도 137이 나온다(아래 "직접 확인하기")

`unable to create native thread`도 `OutOfMemoryError`지만 메모리가 아니라 `--pids-limit`에 걸린 것이라 RE다.

## runner와 제출 코드를 떼어 놓는 방법

처음에는 tini, runner, 제출 코드가 모두 같은 사용자(nobody)로 돌았다. 리눅스에서 같은 사용자의 프로세스끼리는
서로 신호를 보내고 `/proc/<pid>/fd`로 입출력을 열 수 있다. runner만 따로 막아 두었지만(읽을 수 없는 `java` 복사본으로
띄우면 `/proc`이 닫힌다) 1번 프로세스(tini)는 열려 있었고, tini의 stdout은 runner의 stdout과 같은 파이프다.
그래서 시간 제한(2초)을 넘기는 풀이가 이렇게 AC를 받았다(`tooSlowSolutionCannotFreezeTheRunnerAndForgeItsResults`).

1. `kill -STOP`으로 runner를 멈춰 시간 제한을 걸지 못하게 한다.
2. 천천히 답을 구한다. 다른 테스트의 입력도 `/tmp/judge/inputs`에서 읽어 미리 푼다.
3. `/proc/1/fd/1`(tini의 stdout)에 모든 테스트의 결과 기록을 "1ms, 정답"으로 꾸며 쓰고 `D`로 끝낸다.

이 밖에도 같은 사용자라서 runner JVM에 Attach API로 붙거나, `kill -QUIT`으로 runner가 스레드 덤프를 stdout에
찍게 해 SYSTEM_ERROR(제출한 코드의 잘못이 아니라는 판정)를 받거나, `/tmp`와 `/dev/mqueue`에 파일을 남겨 다음 테스트로
미리 구한 답을 넘길 수 있었다.

지금은 runner와 tini가 root이고 제출 코드만 nobody다. 사용자가 다르고 제출 코드에는 특권이 없으며, 나머지 통로는
컨테이너 설정과 runner가 막는다:

| 제출 코드가 하려는 일 | 결과 |
| --- | --- |
| runner나 tini에 신호 보내기(멈추기, 죽이기, 스레드 덤프) | `Operation not permitted` |
| `/proc/1/fd/1`, `/proc/<runner>/fd/1`을 열어 가짜 결과 쓰기 | `Permission denied` |
| Attach API로 runner JVM에 붙기 | 실패. runner는 `-XX:+DisableAttachMechanism`으로도 막아 둔다 |
| 다른 테스트의 입력 읽기 | 입력 폴더가 `rwx------`라 `Permission denied` |
| `/tmp`, 작업 폴더, 클래스 파일에 무언가 남기기 | 모두 root 것이라 `Permission denied` |
| `/dev/mqueue`에 메시지 큐 만들기 | `queues_max=0`이라 `No space left on device` |
| SysV IPC 객체 만들기(`ipcmk`, perl의 `shmget`) | `kernel.shmmni=0` 등이라 공유 메모리와 메시지 큐는 `No space left on device`, 세마포어는 `Invalid argument` |
| 첫 스레드만 끝낸 프로세스를 남겨 시간을 잰 뒤에 답 쓰기, 다음 테스트까지 살아남기 | runner가 스레드마다 살펴 SIGKILL로 끝낸다(위 "남은 프로세스 정리") |

runner JVM은 `-XX:+DisplayVMOutputToStderr`로도 띄운다. JVM이 스스로 찍는 메시지가 결과를 보내는 stdout에 섞이지
않게 하는 두 번째 안전장치다. `MaliciousSubmissionJudgeTest`가 위 공격을 하나씩 해 보고, 막혔으면 정답 풀이로
답해 AC를 받는지(또는 시간 초과나 오답으로 끝나는지) 확인한다.

### 네이티브 코드

제출은 Java 소스 하나지만, 제출 코드가 네이티브 코드(기계어)도 실행할 수 있다고 보고 막는다. "순수 Java로는
어렵다"에 기댈 수 없기 때문이다.

- 바탕 이미지에 든 perl은 `syscall`로 아무 시스템 콜이나 부를 수 있다. `memfd_create`로 메모리 위에 파일을 만들어
  실행 파일을 쓰고 `/proc/self/fd/<번호>`를 실행하면, 쓸 수 있는 폴더가 없고 `/tmp`가 `noexec`여도 직접 만든
  프로그램이 돈다. `MaliciousSubmissionJudgeTest`의 좀비 리더 도우미가 이렇게 뜬다(소스는 테스트 옆의
  `zombie-leader-aarch64.s`).
- 제출 코드가 `java --enable-preview`로 자식 JVM을 띄우면, 그 JVM은 Java 21의 미리 보기 기능인 FFM
  (`java.lang.foreign`)으로 C 함수를 부를 수 있다. 그래서 이미지에서 perl을 지우는 것만으로는 막을 수 없다.

그래서 위 표의 막는 방법은 모두 nobody가 시스템 콜을 직접 불러도 통하는 것들이다. 특권이 없고 되찾을 수도 없고
(`no-new-privileges`), 쓸 수 있는 곳이 없고, IPC 객체를 만들 수 없고(sysctl), 남은 프로세스는 스레드까지 살펴 끝낸다.

## 알려진 한계

- RE 메시지에는 예외 메시지가 그대로 나온다. 제출 코드가 자기 입력을 예외 메시지에 넣으면, 실패한 그 테스트의 입력
  일부(1KB까지)가 보인다. 다른 테스트의 입력은 읽을 수 없다.
- 한 제출의 테스트는 모두 컨테이너 하나에서 돈다. 파일, POSIX·SysV IPC, 남은 프로세스처럼 알려진 통로는 막았지만,
  네이티브 코드까지 쓰는 제출이 커널 안에 다른 흔적을 남겨 다음 테스트로 무언가 넘길 길이 없다고 장담하지는 못한다.
  테스트마다 컨테이너를 새로 띄우면 통째로 막을 수 있지만 테스트마다 0.5초쯤 더 든다.
- runner는 테스트 하나의 출력을 메모리(`-Xmx64m`)에 모은다. 기대 출력이 10MB를 넘는 문제를 넣으려면 runner의
  `-Xmx`를 늘려야 한다.
- 시간은 CPU 시간이 아니라 벽시계 시간이다. 컴퓨터가 바쁘면 조금 늘어난다. JVM은 자기가 띄운 자식 프로세스가
  살아 있으면 끝나는 데 0.4초쯤 더 걸리는데, 이것도 실행 시간에 들어간다.

## 직접 확인하기

```bash
docker image inspect coding-battle/judge-java:1 --format '{{.Id}}'           # 이미지가 있는지
docker ps -a --filter name=judge-                                             # 채점 컨테이너 목록(채점 중이 아니면 보통 비어 있다)
docker ps -aq --filter name=judge- --filter status=created | xargs -r docker rm # 시작하지 못하고 남은(Created) 컨테이너만 정리. 없으면 아무것도 하지 않는다
```

도는 컨테이너는 채점을 마치면 `--rm` 덕에 저절로 지워진다. 워커를 `kill -9`로 죽여 혼자 남은 컨테이너도 채점을 마저
하고 사라진다. 저절로 지워지지 않는 것은 시작하지 못한 컨테이너(Created)뿐이라서 위 명령은 그것만 지운다.

채점 중인 컨테이너는 `docker rm -f`로 지우지 않는다. 컨테이너가 SIGKILL(137)로 끝나는데, 호스트는 테스트를 돌리던 중의
137을 메모리 부족으로 보므로(위 "메모리") 맞는 코드도 MLE로 판정한다(테스트를 돌리던 중이 아니면 SYSTEM_ERROR). 워커는
그 판정을 그대로 api에 보내고, api는 처음 받은 결과를 바꾸지 않는다. 그래서 `docker rm -f`는 워커와 채점기
테스트(`./gradlew :judge-core:test`)를 모두 끈 뒤에만 쓴다.

채점기 테스트(`./gradlew :judge-core:test`)가 진짜 Docker로 정답 풀이 5개, 느린 풀이, 오답, 컴파일 오류, 악성 코드
24가지, 동시 채점, 이미지·Docker가 없을 때, 제한 시간 안전장치, docker 명령(`docker create`, `docker start`)이 신호를
받았을 때(runner가 인사하기 전도)를 확인한다.
좀비 리더 도우미를 쓰는 두 테스트는 도우미가 aarch64(arm64)용이라 다른 CPU에서는 건너뛴다.
