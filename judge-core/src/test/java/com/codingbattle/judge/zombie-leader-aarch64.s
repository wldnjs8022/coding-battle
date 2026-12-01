// 좀비 리더 도우미. aarch64 리눅스용 아주 작은 프로그램으로, libc 없이 시스템 콜만 쓴다.
// MaliciousSubmissionJudgeTest의 ZOMBIE_LEADER_HELPER(16진수 문자열)가 이 파일을 어셈블한 ELF다.
//
// 하는 일
//   1. 첫 스레드(스레드 그룹 리더)가 같은 프로세스 안에 스레드를 하나 더 만들고(clone + CLONE_THREAD) 자기만
//      끝낸다(exit. 프로세스 전체를 끝내는 exit_group이 아니다). 그러면 /proc/<pid>/stat에는 첫 스레드의 상태인
//      Z(좀비)가 보이지만, 프로세스는 남은 스레드로 계속 살아 있고 물려받은 파일(테스트의 stdout 파이프 등)도 그대로
//      쥐고 있다. /proc/<pid>/stat 하나만 보고 "이미 끝난 프로세스"라고 여기는 정리 코드를 속인다.
//   2. 남은 스레드는
//      - 인자가 없으면 영원히 잔다.
//      - 인자가 있으면, 자기를 띄운 프로세스(제출 코드)가 끝나 부모가 1번 프로세스(tini)로 바뀔 때까지 기다렸다가
//        0.3초 더 기다린 뒤 argv[1]을 실행한다(execve). 제출 코드가 끝난 뒤에 몰래 이어서 도는 프로그램이 된다.
//
// 다시 만들기. 채점 이미지에 binutils(as, ld, strip)가 들어 있다. 이 파일이 있는 폴더에서:
//   docker run --rm --network none -v "$PWD":/src:ro --entrypoint sh coding-battle/judge-java:1 -c \
//     'as -o /tmp/h.o /src/zombie-leader-aarch64.s && ld -N -s --build-id=none -o /tmp/h /tmp/h.o \
//      && strip --strip-section-headers /tmp/h && od -An -v -tx1 /tmp/h | tr -d " \n"'
// ld -N은 코드와 데이터를 한 덩어리(쓰기와 실행이 모두 되는 세그먼트)로 묶어 파일을 작게 만든다. 그래서 ld가
// "LOAD segment with RWX permissions" 경고를 내는데, 테스트용 도우미라서 상관없다. 결과는 376바이트다.
//
// 시스템 콜 번호(aarch64): exit 93, exit_group 94, nanosleep 101, getppid 173, clone 220, execve 221

    .global _start
    .text
_start:
    mov     x19, sp                 // 시작할 때의 스택: [sp] = argc, [sp+8] = argv[0], [sp+16] = argv[1], ...

    // clone(flags, 새 스레드의 스택, 0, 0, 0)
    movz    x0, #0x0f00
    movk    x0, #0x5, lsl #16       // 0x50f00 = CLONE_VM|CLONE_FS|CLONE_FILES|CLONE_SIGHAND|CLONE_THREAD|CLONE_SYSVSEM
    ldr     x1, =stack_top
    mov     x2, xzr
    mov     x3, xzr
    mov     x4, xzr
    mov     x8, #220                // clone
    svc     #0
    cbz     x0, thread              // 새 스레드에는 0이 돌아온다

    // 첫 스레드: 자기만 끝낸다.
    mov     x0, xzr
    mov     x8, #93                 // exit
    svc     #0

thread:
    ldr     x9, [x19]               // argc
    cmp     x9, #1
    b.gt    wait_until_orphaned

sleep_forever:
    ldr     x0, =one_second
    mov     x1, xzr
    mov     x8, #101                // nanosleep
    svc     #0
    b       sleep_forever

wait_until_orphaned:
    mov     x8, #173                // getppid
    svc     #0
    cmp     x0, #1
    b.eq    run_program
    ldr     x0, =ten_ms
    mov     x1, xzr
    mov     x8, #101                // nanosleep
    svc     #0
    b       wait_until_orphaned

run_program:
    ldr     x0, =three_hundred_ms
    mov     x1, xzr
    mov     x8, #101                // nanosleep
    svc     #0
    add     x1, x19, #16            // &argv[1]
    ldr     x0, [x1]                // argv[1]
    add     x2, x19, x9, lsl #3
    add     x2, x2, #16             // envp = sp + 8 * (argc + 2)
    mov     x8, #221                // execve
    svc     #0
    mov     x0, #127                // execve가 실패하면 프로세스 전체를 끝낸다
    mov     x8, #94                 // exit_group
    svc     #0

    .data
    .balign 8
one_second:       .quad 1, 0        // struct timespec { 초, 나노초 }
ten_ms:           .quad 0, 10000000
three_hundred_ms: .quad 0, 300000000

    .bss
    .balign 16
    .space  4096                    // 새 스레드의 스택. 아래로 자란다
stack_top:
