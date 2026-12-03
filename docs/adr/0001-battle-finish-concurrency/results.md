# 대결 끝내기 동시성 실험 결과

`./gradlew :api:concurrencyLab -Plab.rounds=99`로 만든 표다(api 테스트의 `ConcurrencyLab`). 판마다의 값은 같은 폴더의 `rounds.csv`에 있다.

- 언제: 2026-12-03 20:19 (KST), 걸린 시간 7분 14초
- 판: 칸(방법 × 상황)마다 99판. 그 앞에 칸마다 1판은 데우기라서 세지 않았다. 판마다 요청 100개를 장벽 하나로 한꺼번에 놓는다(S5는 열어 둔 제출 하나와 확인 99개, S6은 채점 결과 둘).
- 순서: 판 번호마다 상황 S1~S6을 차례로 돌고, 상황마다 방법 여섯을 섞은 순서로 한 판씩 했다.
- 1초마다 도는 스케줄러는 멈춰 두었다. 판이 끝나면 확인을 한 번 더 한다(1초 뒤의 스케줄러를 대신한다).

## 환경

| 항목 | 값 |
|---|---|
| 컴퓨터 | Apple M5, 코어 10개, 메모리 24.0 GiB, Mac OS X 26.6.2 (aarch64) |
| JVM | OpenJDK 64-Bit Server VM 21.0.12.1, 최대 힙 0.5 GiB |
| Docker | Docker Desktop 29.7.2, CPU 10개, 메모리 7.7 GiB |
| Testcontainers | 2.0.5 |
| MySQL | 8.4.13 (이미지 mysql:8.4), 기본 격리 수준 REPEATABLE-READ(대결을 바꾸는 트랜잭션은 READ COMMITTED), innodb_lock_wait_timeout 50초 |
| RabbitMQ | 이미지 rabbitmq:4-management |
| 연결 풀 | HikariCP 7.0.2, 최대 10개, 연결 기다림 상한 30000 ms |
| Spring Boot | 4.1.3 |

## 표 1. 맞았나

틀린 판은 아래 넷 중 하나라도 있는 판이다. 한 판에 여럿이 있을 수 있다.

| 상황 | 방법 | 판 | 틀린 판 | 틀린 끝 상태 | 이른 종료 | 종료 소식 중복 | 소식과 DB가 다름 | 끝(판 수) |
|---|---|--:|--:|--:|--:|--:|--:|---|
| S1 동시 정답 | PESSIMISTIC | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 99 |
| S1 동시 정답 | CONDITIONAL | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 99 |
| S1 동시 정답 | OPTIMISTIC | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 99 |
| S1 동시 정답 | NAIVE_CONDITIONAL | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 99 |
| S1 동시 정답 | NAIVE_OPTIMISTIC | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 99 |
| S1 동시 정답 | NAIVE_RESULT | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 99 |
| S2 정답과 시간 종료 | PESSIMISTIC | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 33, TIME_UP 66 |
| S2 정답과 시간 종료 | CONDITIONAL | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 33, TIME_UP 66 |
| S2 정답과 시간 종료 | OPTIMISTIC | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 33, TIME_UP 66 |
| S2 정답과 시간 종료 | NAIVE_CONDITIONAL | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 33, TIME_UP 66 |
| S2 정답과 시간 종료 | NAIVE_OPTIMISTIC | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 33, TIME_UP 66 |
| S2 정답과 시간 종료 | NAIVE_RESULT | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 33, TIME_UP 66 |
| S3 FINISHING | PESSIMISTIC | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 33, TIME_UP 66 |
| S3 FINISHING | CONDITIONAL | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 33, TIME_UP 66 |
| S3 FINISHING | OPTIMISTIC | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 33, TIME_UP 66 |
| S3 FINISHING | NAIVE_CONDITIONAL | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 33, TIME_UP 66 |
| S3 FINISHING | NAIVE_OPTIMISTIC | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 33, TIME_UP 66 |
| S3 FINISHING | NAIVE_RESULT | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 33, TIME_UP 66 |
| S4 혼합 | PESSIMISTIC | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 2, FORFEIT 96, OPPONENT_CANNOT_WIN 1 |
| S4 혼합 | CONDITIONAL | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 2, FORFEIT 96, OPPONENT_CANNOT_WIN 1 |
| S4 혼합 | OPTIMISTIC | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 2, FORFEIT 96, OPPONENT_CANNOT_WIN 1 |
| S4 혼합 | NAIVE_CONDITIONAL | 99 | 66 | 13 | 0 | 0 | 66 | FORFEIT 99 |
| S4 혼합 | NAIVE_OPTIMISTIC | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 3, FORFEIT 95, OPPONENT_CANNOT_WIN 1 |
| S4 혼합 | NAIVE_RESULT | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 2, FORFEIT 95, OPPONENT_CANNOT_WIN 2 |
| S5 마감 직전 제출 | PESSIMISTIC | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 33, TIME_UP 66 |
| S5 마감 직전 제출 | CONDITIONAL | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 33, TIME_UP 66 |
| S5 마감 직전 제출 | OPTIMISTIC | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 33, TIME_UP 66 |
| S5 마감 직전 제출 | NAIVE_CONDITIONAL | 99 | 99 | 99 | 99 | 0 | 0 | TIME_UP 99 |
| S5 마감 직전 제출 | NAIVE_OPTIMISTIC | 99 | 99 | 99 | 99 | 0 | 0 | TIME_UP 99 |
| S5 마감 직전 제출 | NAIVE_RESULT | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 33, TIME_UP 66 |
| S6 결과 둘이 겹침 | PESSIMISTIC | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 33, OPPONENT_CANNOT_WIN 33, TIME_UP 33 |
| S6 결과 둘이 겹침 | CONDITIONAL | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 33, OPPONENT_CANNOT_WIN 33, TIME_UP 33 |
| S6 결과 둘이 겹침 | OPTIMISTIC | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 33, OPPONENT_CANNOT_WIN 33, TIME_UP 33 |
| S6 결과 둘이 겹침 | NAIVE_CONDITIONAL | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 33, OPPONENT_CANNOT_WIN 33, TIME_UP 33 |
| S6 결과 둘이 겹침 | NAIVE_OPTIMISTIC | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 33, OPPONENT_CANNOT_WIN 33, TIME_UP 33 |
| S6 결과 둘이 겹침 | NAIVE_RESULT | 99 | 0 | 0 | 0 | 0 | 0 | BOTH_SOLVED 33, OPPONENT_CANNOT_WIN 33, TIME_UP 33 |

## 표 2. 얼마나 걸렸나 (ms)

| 상황 | 방법 | 판 p50 | 판 p95 | 요청 p50 | 요청 p95 | 요청 최대 | 연결 대기(요청당 평균) | 확인이 끝낸 판 |
|---|---|--:|--:|--:|--:|--:|--:|--:|
| S1 동시 정답 | PESSIMISTIC | 35.5 | 44.8 | 22.8 | 36.5 | 47.1 | 18.4 | 0 |
| S1 동시 정답 | CONDITIONAL | 25.7 | 31.5 | 15.9 | 25.2 | 42.6 | 12.7 | 0 |
| S1 동시 정답 | OPTIMISTIC | 25.2 | 29.6 | 15.3 | 24.5 | 39.9 | 12.3 | 0 |
| S1 동시 정답 | NAIVE_CONDITIONAL | 25.3 | 29.5 | 15.5 | 24.6 | 34.7 | 12.3 | 39 |
| S1 동시 정답 | NAIVE_OPTIMISTIC | 25.4 | 30.3 | 15.6 | 25.0 | 35.7 | 12.5 | 0 |
| S1 동시 정답 | NAIVE_RESULT | 25.7 | 31.9 | 16.0 | 25.5 | 33.9 | 12.7 | 0 |
| S2 정답과 시간 종료 | PESSIMISTIC | 33.9 | 43.0 | 21.2 | 35.4 | 46.2 | 17.4 | 0 |
| S2 정답과 시간 종료 | CONDITIONAL | 28.8 | 34.2 | 18.9 | 28.7 | 38.0 | 15.4 | 0 |
| S2 정답과 시간 종료 | OPTIMISTIC | 28.0 | 32.0 | 18.0 | 27.3 | 48.5 | 14.6 | 0 |
| S2 정답과 시간 종료 | NAIVE_CONDITIONAL | 25.5 | 31.5 | 15.7 | 25.1 | 37.6 | 12.8 | 0 |
| S2 정답과 시간 종료 | NAIVE_OPTIMISTIC | 28.3 | 34.8 | 18.4 | 28.1 | 58.1 | 15.1 | 0 |
| S2 정답과 시간 종료 | NAIVE_RESULT | 28.6 | 34.2 | 18.7 | 28.3 | 42.8 | 15.3 | 0 |
| S3 FINISHING | PESSIMISTIC | 48.6 | 66.9 | 27.4 | 51.0 | 83.6 | 22.6 | 0 |
| S3 FINISHING | CONDITIONAL | 29.6 | 37.4 | 15.9 | 28.3 | 52.7 | 13.0 | 0 |
| S3 FINISHING | OPTIMISTIC | 28.9 | 34.4 | 15.7 | 27.6 | 36.1 | 12.7 | 0 |
| S3 FINISHING | NAIVE_CONDITIONAL | 28.2 | 34.6 | 15.5 | 27.1 | 41.7 | 12.5 | 13 |
| S3 FINISHING | NAIVE_OPTIMISTIC | 28.5 | 33.2 | 15.6 | 27.3 | 36.9 | 12.6 | 0 |
| S3 FINISHING | NAIVE_RESULT | 29.4 | 34.0 | 15.8 | 27.9 | 34.3 | 12.8 | 5 |
| S4 혼합 | PESSIMISTIC | 33.8 | 45.3 | 20.4 | 34.3 | 60.6 | 16.8 | 0 |
| S4 혼합 | CONDITIONAL | 24.7 | 29.4 | 14.7 | 24.0 | 38.7 | 12.0 | 0 |
| S4 혼합 | OPTIMISTIC | 25.3 | 31.0 | 15.4 | 25.4 | 56.6 | 12.7 | 0 |
| S4 혼합 | NAIVE_CONDITIONAL | 24.3 | 30.3 | 14.5 | 23.9 | 54.0 | 11.9 | 0 |
| S4 혼합 | NAIVE_OPTIMISTIC | 25.7 | 31.2 | 15.6 | 25.3 | 33.6 | 12.7 | 0 |
| S4 혼합 | NAIVE_RESULT | 24.6 | 31.9 | 14.9 | 24.8 | 45.0 | 12.2 | 0 |
| S5 마감 직전 제출 | PESSIMISTIC | 58.5 | 73.3 | 33.2 | 59.4 | 84.4 | 27.3 | 0 |
| S5 마감 직전 제출 | CONDITIONAL | 35.2 | 42.5 | 22.9 | 36.0 | 44.4 | 19.3 | 0 |
| S5 마감 직전 제출 | OPTIMISTIC | 35.6 | 46.1 | 23.0 | 36.8 | 62.8 | 19.5 | 0 |
| S5 마감 직전 제출 | NAIVE_CONDITIONAL | 26.5 | 33.6 | 16.8 | 27.2 | 54.4 | 14.4 | 99 |
| S5 마감 직전 제출 | NAIVE_OPTIMISTIC | 26.5 | 32.0 | 17.2 | 26.6 | 33.2 | 14.6 | 99 |
| S5 마감 직전 제출 | NAIVE_RESULT | 34.7 | 43.3 | 22.4 | 34.9 | 46.9 | 18.9 | 0 |
| S6 결과 둘이 겹침 | PESSIMISTIC | 4.2 | 6.5 | 3.6 | 5.6 | 7.7 | 0.1 | 0 |
| S6 결과 둘이 겹침 | CONDITIONAL | 5.0 | 8.1 | 4.5 | 7.5 | 11.1 | 0.0 | 0 |
| S6 결과 둘이 겹침 | OPTIMISTIC | 4.9 | 8.5 | 4.1 | 6.5 | 9.7 | 0.1 | 0 |
| S6 결과 둘이 겹침 | NAIVE_CONDITIONAL | 3.0 | 4.5 | 2.8 | 4.1 | 6.9 | 0.1 | 99 |
| S6 결과 둘이 겹침 | NAIVE_OPTIMISTIC | 4.7 | 6.7 | 3.9 | 5.9 | 11.0 | 0.1 | 0 |
| S6 결과 둘이 겹침 | NAIVE_RESULT | 3.3 | 5.0 | 3.0 | 4.8 | 6.3 | 0.1 | 95 |

## 표 3. 무엇을 기다리고 무엇과 부딪혔나

판당 평균이다. 데드락, 그만둠, 요청 예외, BATTLE_BUSY는 모든 판의 합이다.

| 상황 | 방법 | 행 잠금 대기 | 행 잠금 시간(ms) | 데드락 | 낙관 충돌 | 낙관 다시 시도 | 낙관 그만둠 | 조건부 0행 | 조건부 고침 | 요청 예외 | BATTLE_BUSY |
|---|---|--:|--:|--:|--:|--:|--:|--:|--:|--:|--:|
| S1 동시 정답 | PESSIMISTIC | 91.9 | 180.7 | 0 | 0.0 | 0.0 | 0 | 0.0 | 0.0 | 0 | 0 |
| S1 동시 정답 | CONDITIONAL | 3.5 | 10.4 | 0 | 0.0 | 0.0 | 0 | 1.8 | 0.5 | 0 | 0 |
| S1 동시 정답 | OPTIMISTIC | 2.7 | 6.3 | 0 | 2.6 | 2.6 | 0 | 0.0 | 0.0 | 0 | 0 |
| S1 동시 정답 | NAIVE_CONDITIONAL | 5.3 | 8.9 | 0 | 0.0 | 0.0 | 0 | 0.0 | 0.0 | 0 | 0 |
| S1 동시 정답 | NAIVE_OPTIMISTIC | 2.5 | 6.5 | 0 | 3.1 | 3.1 | 0 | 0.0 | 0.0 | 0 | 0 |
| S1 동시 정답 | NAIVE_RESULT | 3.5 | 10.6 | 0 | 0.0 | 0.0 | 0 | 2.1 | 0.6 | 0 | 0 |
| S2 정답과 시간 종료 | PESSIMISTIC | 95.4 | 179.5 | 0 | 0.0 | 0.0 | 0 | 0.0 | 0.0 | 0 | 0 |
| S2 정답과 시간 종료 | CONDITIONAL | 10.8 | 48.7 | 0 | 0.0 | 0.0 | 0 | 10.3 | 0.0 | 0 | 0 |
| S2 정답과 시간 종료 | OPTIMISTIC | 10.8 | 42.6 | 0 | 10.3 | 10.3 | 0 | 0.0 | 0.0 | 0 | 0 |
| S2 정답과 시간 종료 | NAIVE_CONDITIONAL | 9.8 | 17.2 | 0 | 0.0 | 0.0 | 0 | 0.0 | 0.0 | 0 | 0 |
| S2 정답과 시간 종료 | NAIVE_OPTIMISTIC | 10.8 | 44.4 | 0 | 10.3 | 10.3 | 0 | 0.0 | 0.0 | 0 | 0 |
| S2 정답과 시간 종료 | NAIVE_RESULT | 10.9 | 48.1 | 0 | 0.0 | 0.0 | 0 | 10.5 | 0.0 | 0 | 0 |
| S3 FINISHING | PESSIMISTIC | 99.0 | 326.1 | 0 | 0.0 | 0.0 | 0 | 0.0 | 0.0 | 0 | 0 |
| S3 FINISHING | CONDITIONAL | 1.0 | 3.2 | 0 | 0.0 | 0.0 | 0 | 1.2 | 0.2 | 0 | 0 |
| S3 FINISHING | OPTIMISTIC | 0.3 | 0.5 | 0 | 2.1 | 2.1 | 0 | 0.0 | 0.0 | 0 | 0 |
| S3 FINISHING | NAIVE_CONDITIONAL | 1.1 | 1.3 | 0 | 0.0 | 0.0 | 0 | 0.0 | 0.0 | 0 | 0 |
| S3 FINISHING | NAIVE_OPTIMISTIC | 0.3 | 0.6 | 0 | 2.4 | 2.4 | 0 | 0.0 | 0.0 | 0 | 0 |
| S3 FINISHING | NAIVE_RESULT | 1.2 | 3.6 | 0 | 0.0 | 0.0 | 0 | 1.9 | 0.2 | 0 | 0 |
| S4 혼합 | PESSIMISTIC | 95.5 | 177.7 | 0 | 0.0 | 0.0 | 0 | 0.0 | 0.0 | 0 | 0 |
| S4 혼합 | CONDITIONAL | 4.6 | 13.6 | 0 | 0.0 | 0.0 | 0 | 3.7 | 0.0 | 0 | 0 |
| S4 혼합 | OPTIMISTIC | 4.7 | 16.5 | 0 | 3.9 | 3.9 | 0 | 0.0 | 0.0 | 0 | 0 |
| S4 혼합 | NAIVE_CONDITIONAL | 3.8 | 8.4 | 0 | 0.0 | 0.0 | 0 | 0.0 | 0.0 | 0 | 0 |
| S4 혼합 | NAIVE_OPTIMISTIC | 5.0 | 17.6 | 0 | 4.2 | 4.2 | 0 | 0.0 | 0.0 | 0 | 0 |
| S4 혼합 | NAIVE_RESULT | 4.5 | 14.0 | 0 | 0.0 | 0.0 | 0 | 3.6 | 0.0 | 0 | 0 |
| S5 마감 직전 제출 | PESSIMISTIC | 99.0 | 419.4 | 0 | 0.0 | 0.0 | 0 | 0.0 | 0.0 | 0 | 0 |
| S5 마감 직전 제출 | CONDITIONAL | 10.0 | 71.1 | 0 | 0.0 | 0.0 | 0 | 9.0 | 1.0 | 0 | 0 |
| S5 마감 직전 제출 | OPTIMISTIC | 10.0 | 71.7 | 0 | 10.0 | 10.0 | 0 | 0.0 | 0.0 | 0 | 0 |
| S5 마감 직전 제출 | NAIVE_CONDITIONAL | 10.0 | 39.2 | 0 | 0.0 | 0.0 | 0 | 0.0 | 0.0 | 0 | 0 |
| S5 마감 직전 제출 | NAIVE_OPTIMISTIC | 10.0 | 46.8 | 0 | 9.0 | 9.0 | 0 | 0.0 | 0.0 | 0 | 0 |
| S5 마감 직전 제출 | NAIVE_RESULT | 10.0 | 69.2 | 0 | 0.0 | 0.0 | 0 | 9.0 | 1.0 | 0 | 0 |
| S6 결과 둘이 겹침 | PESSIMISTIC | 1.0 | 1.3 | 0 | 0.0 | 0.0 | 0 | 0.0 | 0.0 | 0 | 0 |
| S6 결과 둘이 겹침 | CONDITIONAL | 1.0 | 1.3 | 0 | 0.0 | 0.0 | 0 | 0.0 | 1.0 | 0 | 0 |
| S6 결과 둘이 겹침 | OPTIMISTIC | 1.0 | 1.0 | 0 | 1.0 | 1.0 | 0 | 0.0 | 0.0 | 0 | 0 |
| S6 결과 둘이 겹침 | NAIVE_CONDITIONAL | 0.0 | 0.0 | 0 | 0.0 | 0.0 | 0 | 0.0 | 0.0 | 0 | 0 |
| S6 결과 둘이 겹침 | NAIVE_OPTIMISTIC | 1.0 | 0.9 | 0 | 1.0 | 1.0 | 0 | 0.0 | 0.0 | 0 | 0 |
| S6 결과 둘이 겹침 | NAIVE_RESULT | 0.0 | 0.0 | 0 | 0.0 | 0.0 | 0 | 0.0 | 0.0 | 0 | 0 |

## 표 4. 요청 종류마다 걸린 시간 (ms, p50 / p95)

| 상황 | 방법 | 확인 | 채점 결과 | 기권 |
|---|---|--:|--:|--:|
| S1 동시 정답 | PESSIMISTIC | 22.8 / 36.5 | 22.6 / 36.6 | - |
| S1 동시 정답 | CONDITIONAL | 15.8 / 25.2 | 16.8 / 25.9 | - |
| S1 동시 정답 | OPTIMISTIC | 15.3 / 24.5 | 16.1 / 25.0 | - |
| S1 동시 정답 | NAIVE_CONDITIONAL | 15.4 / 24.6 | 15.8 / 24.7 | - |
| S1 동시 정답 | NAIVE_OPTIMISTIC | 15.5 / 25.0 | 16.2 / 25.3 | - |
| S1 동시 정답 | NAIVE_RESULT | 15.9 / 25.4 | 16.9 / 25.8 | - |
| S2 정답과 시간 종료 | PESSIMISTIC | 21.1 / 35.4 | 21.1 / 35.7 | 21.5 / 35.4 |
| S2 정답과 시간 종료 | CONDITIONAL | 18.9 / 28.6 | 20.0 / 29.7 | 19.0 / 28.8 |
| S2 정답과 시간 종료 | OPTIMISTIC | 18.0 / 27.2 | 19.1 / 27.9 | 18.2 / 27.5 |
| S2 정답과 시간 종료 | NAIVE_CONDITIONAL | 15.6 / 25.0 | 16.6 / 25.6 | 16.0 / 25.6 |
| S2 정답과 시간 종료 | NAIVE_OPTIMISTIC | 18.3 / 28.0 | 19.2 / 28.6 | 18.5 / 28.4 |
| S2 정답과 시간 종료 | NAIVE_RESULT | 18.6 / 28.2 | 19.6 / 29.5 | 19.0 / 28.6 |
| S3 FINISHING | PESSIMISTIC | 27.4 / 50.8 | 29.3 / 58.4 | - |
| S3 FINISHING | CONDITIONAL | 15.8 / 28.1 | 21.6 / 32.5 | - |
| S3 FINISHING | OPTIMISTIC | 15.7 / 27.4 | 19.4 / 30.5 | - |
| S3 FINISHING | NAIVE_CONDITIONAL | 15.5 / 27.0 | 18.9 / 30.2 | - |
| S3 FINISHING | NAIVE_OPTIMISTIC | 15.6 / 27.1 | 19.5 / 30.3 | - |
| S3 FINISHING | NAIVE_RESULT | 15.8 / 27.7 | 21.2 / 31.1 | - |
| S4 혼합 | PESSIMISTIC | 20.3 / 34.3 | 20.0 / 32.8 | 20.8 / 34.8 |
| S4 혼합 | CONDITIONAL | 14.5 / 24.0 | 15.8 / 24.1 | 15.2 / 24.2 |
| S4 혼합 | OPTIMISTIC | 15.1 / 25.3 | 16.3 / 25.5 | 15.9 / 25.6 |
| S4 혼합 | NAIVE_CONDITIONAL | 14.3 / 23.8 | 15.6 / 24.2 | 14.9 / 24.0 |
| S4 혼합 | NAIVE_OPTIMISTIC | 15.3 / 25.2 | 16.9 / 25.8 | 16.0 / 25.4 |
| S4 혼합 | NAIVE_RESULT | 14.6 / 24.7 | 16.0 / 25.7 | 15.4 / 24.8 |
| S5 마감 직전 제출 | PESSIMISTIC | 33.2 / 59.4 | - | - |
| S5 마감 직전 제출 | CONDITIONAL | 22.9 / 36.0 | - | - |
| S5 마감 직전 제출 | OPTIMISTIC | 23.0 / 36.8 | - | - |
| S5 마감 직전 제출 | NAIVE_CONDITIONAL | 16.8 / 27.2 | - | - |
| S5 마감 직전 제출 | NAIVE_OPTIMISTIC | 17.2 / 26.6 | - | - |
| S5 마감 직전 제출 | NAIVE_RESULT | 22.4 / 34.9 | - | - |
| S6 결과 둘이 겹침 | PESSIMISTIC | - | 3.6 / 5.6 | - |
| S6 결과 둘이 겹침 | CONDITIONAL | - | 4.5 / 7.5 | - |
| S6 결과 둘이 겹침 | OPTIMISTIC | - | 4.1 / 6.5 | - |
| S6 결과 둘이 겹침 | NAIVE_CONDITIONAL | - | 2.8 / 4.1 | - |
| S6 결과 둘이 겹침 | NAIVE_OPTIMISTIC | - | 3.9 / 5.9 | - |
| S6 결과 둘이 겹침 | NAIVE_RESULT | - | 3.0 / 4.8 | - |

## 표 5. 누가 끝냈나 (판 수)

종료 소식(BATTLE_FINISHED)을 보낸 쪽이다. 판 안의 확인과 판 뒤의 확인을 더하면 표 2의 "확인이 끝낸 판"이다.

| 상황 | 방법 | 채점 결과 | 기권 | 판 안의 확인 | 판 뒤의 확인 | 그 밖 |
|---|---|--:|--:|--:|--:|--:|
| S1 동시 정답 | PESSIMISTIC | 99 | 0 | 0 | 0 | 0 |
| S1 동시 정답 | CONDITIONAL | 99 | 0 | 0 | 0 | 0 |
| S1 동시 정답 | OPTIMISTIC | 99 | 0 | 0 | 0 | 0 |
| S1 동시 정답 | NAIVE_CONDITIONAL | 60 | 0 | 39 | 0 | 0 |
| S1 동시 정답 | NAIVE_OPTIMISTIC | 99 | 0 | 0 | 0 | 0 |
| S1 동시 정답 | NAIVE_RESULT | 99 | 0 | 0 | 0 | 0 |
| S2 정답과 시간 종료 | PESSIMISTIC | 99 | 0 | 0 | 0 | 0 |
| S2 정답과 시간 종료 | CONDITIONAL | 99 | 0 | 0 | 0 | 0 |
| S2 정답과 시간 종료 | OPTIMISTIC | 99 | 0 | 0 | 0 | 0 |
| S2 정답과 시간 종료 | NAIVE_CONDITIONAL | 99 | 0 | 0 | 0 | 0 |
| S2 정답과 시간 종료 | NAIVE_OPTIMISTIC | 99 | 0 | 0 | 0 | 0 |
| S2 정답과 시간 종료 | NAIVE_RESULT | 99 | 0 | 0 | 0 | 0 |
| S3 FINISHING | PESSIMISTIC | 99 | 0 | 0 | 0 | 0 |
| S3 FINISHING | CONDITIONAL | 99 | 0 | 0 | 0 | 0 |
| S3 FINISHING | OPTIMISTIC | 99 | 0 | 0 | 0 | 0 |
| S3 FINISHING | NAIVE_CONDITIONAL | 86 | 0 | 10 | 3 | 0 |
| S3 FINISHING | NAIVE_OPTIMISTIC | 99 | 0 | 0 | 0 | 0 |
| S3 FINISHING | NAIVE_RESULT | 94 | 0 | 5 | 0 | 0 |
| S4 혼합 | PESSIMISTIC | 3 | 96 | 0 | 0 | 0 |
| S4 혼합 | CONDITIONAL | 3 | 96 | 0 | 0 | 0 |
| S4 혼합 | OPTIMISTIC | 3 | 96 | 0 | 0 | 0 |
| S4 혼합 | NAIVE_CONDITIONAL | 0 | 99 | 0 | 0 | 0 |
| S4 혼합 | NAIVE_OPTIMISTIC | 4 | 95 | 0 | 0 | 0 |
| S4 혼합 | NAIVE_RESULT | 4 | 95 | 0 | 0 | 0 |
| S5 마감 직전 제출 | PESSIMISTIC | 99 | 0 | 0 | 0 | 0 |
| S5 마감 직전 제출 | CONDITIONAL | 99 | 0 | 0 | 0 | 0 |
| S5 마감 직전 제출 | OPTIMISTIC | 99 | 0 | 0 | 0 | 0 |
| S5 마감 직전 제출 | NAIVE_CONDITIONAL | 0 | 0 | 99 | 0 | 0 |
| S5 마감 직전 제출 | NAIVE_OPTIMISTIC | 0 | 0 | 99 | 0 | 0 |
| S5 마감 직전 제출 | NAIVE_RESULT | 99 | 0 | 0 | 0 | 0 |
| S6 결과 둘이 겹침 | PESSIMISTIC | 99 | 0 | 0 | 0 | 0 |
| S6 결과 둘이 겹침 | CONDITIONAL | 99 | 0 | 0 | 0 | 0 |
| S6 결과 둘이 겹침 | OPTIMISTIC | 99 | 0 | 0 | 0 | 0 |
| S6 결과 둘이 겹침 | NAIVE_CONDITIONAL | 0 | 0 | 0 | 99 | 0 |
| S6 결과 둘이 겹침 | NAIVE_OPTIMISTIC | 99 | 0 | 0 | 0 | 0 |
| S6 결과 둘이 겹침 | NAIVE_RESULT | 4 | 0 | 0 | 95 | 0 |

## 틀린 판의 예

칸마다 처음 2판까지. 내용은 `FinishRace.Observation#violations`가 남긴 그대로다(Outcome은 상태, 이유, 승자, 받아들여진 기권, 제출, 두 사람의 성적 순서다).

### S4 혼합, NAIVE_CONDITIONAL (66/99판)

```
판 0 (경우 0)
NOT_SERIAL: Outcome[status=FINISHED, reason=FORFEIT, winnerUserId=111, forfeitedBy=112, submissions=[SubmissionState[id=93, userId=111, done=true, verdict=AC], SubmissionState[id=94, userId=112, done=true, verdict=AC]], participants=[Standing[userId=111, wrongCount=0, solved=true, scoreSeconds=10], Standing[userId=112, wrongCount=0, solved=true, scoreSeconds=12]]] is not the outcome of any serial order of the same requests:
  Outcome[status=FINISHED, reason=FORFEIT, winnerUserId=111, forfeitedBy=112, submissions=[SubmissionState[id=93, userId=111, done=true, verdict=AC], SubmissionState[id=94, userId=112, done=true, verdict=AC]], participants=[Standing[userId=111, wrongCount=0, solved=true, scoreSeconds=10], Standing[userId=112, wrongCount=0, solved=false, scoreSeconds=null]]]
  Outcome[status=FINISHED, reason=FORFEIT, winnerUserId=112, forfeitedBy=111, submissions=[SubmissionState[id=93, userId=111, done=true, verdict=AC], SubmissionState[id=94, userId=112, done=true, verdict=AC]], participants=[Standing[userId=111, wrongCount=0, solved=false, scoreSeconds=null], Standing[userId=112, wrongCount=0, solved=true, scoreSeconds=12]]]
  Outcome[status=FINISHED, reason=FORFEIT, winnerUserId=111, forfeitedBy=112, submissions=[SubmissionState[id=93, userId=111, done=true, verdict=AC], SubmissionState[id=94, userId=112, done=true, verdict=AC]], participants=[Standing[userId=111, wrongCount=0, solved=false, scoreSeconds=null], Standing[userId=112, wrongCount=0, solved=false, scoreSeconds=null]]]
  …
MESSAGE_DIFFERS_FROM_DB: message FORFEIT winner 111 [Standing[userId=111, wrongCount=0, solved=false, scoreSeconds=null], Standing[userId=112, wrongCount=0, solved=true, scoreSeconds=12]] but DB FORFEIT winner 111 [Standing[userId=111, wrongCount=0, solved=true, scoreSeconds=10], Standing[userId=112, wrongCount=0, solved=true, scoreSeconds=12]]
```

```
판 1 (경우 1)
MESSAGE_DIFFERS_FROM_DB: message FORFEIT winner 189 [Standing[userId=189, wrongCount=0, solved=false, scoreSeconds=null], Standing[userId=190, wrongCount=0, solved=false, scoreSeconds=null]] but DB FORFEIT winner 189 [Standing[userId=189, wrongCount=0, solved=false, scoreSeconds=null], Standing[userId=190, wrongCount=1, solved=false, scoreSeconds=null]]
```

### S5 마감 직전 제출, NAIVE_CONDITIONAL (99/99판)

```
판 0 (경우 0)
NOT_SERIAL: Outcome[status=FINISHED, reason=TIME_UP, winnerUserId=null, forfeitedBy=null, submissions=[SubmissionState[id=106, userId=127, done=false, verdict=null]], participants=[Standing[userId=127, wrongCount=0, solved=false, scoreSeconds=null], Standing[userId=128, wrongCount=0, solved=false, scoreSeconds=null]]] is not the outcome of any serial order of the same requests:
  Outcome[status=FINISHED, reason=TIME_UP, winnerUserId=null, forfeitedBy=null, submissions=[], participants=[Standing[userId=127, wrongCount=0, solved=false, scoreSeconds=null], Standing[userId=128, wrongCount=0, solved=false, scoreSeconds=null]]]
  Outcome[status=FINISHING, reason=null, winnerUserId=null, forfeitedBy=null, submissions=[SubmissionState[id=106, userId=127, done=false, verdict=null]], participants=[Standing[userId=127, wrongCount=0, solved=false, scoreSeconds=null], Standing[userId=128, wrongCount=0, solved=false, scoreSeconds=null]]]
NOT_EXPECTED: expected Expected[status=FINISHING, reason=null, winnerUserId=null] but was Outcome[status=FINISHED, reason=TIME_UP, winnerUserId=null, forfeitedBy=null, submissions=[SubmissionState[id=106, userId=127, done=false, verdict=null]], participants=[Standing[userId=127, wrongCount=0, solved=false, scoreSeconds=null], Standing[userId=128, wrongCount=0, solved=false, scoreSeconds=null]]]
PREMATURE_FINISH: finished as TIME_UP while [SubmissionState[id=106, userId=127, done=false, verdict=null]] was still being judged
```

```
판 1 (경우 1)
NOT_SERIAL: Outcome[status=FINISHED, reason=TIME_UP, winnerUserId=202, forfeitedBy=null, submissions=[SubmissionState[id=187, userId=202, done=true, verdict=WA], SubmissionState[id=188, userId=202, done=true, verdict=AC], SubmissionState[id=189, userId=201, done=false, verdict=null]], participants=[Standing[userId=201, wrongCount=0, solved=false, scoreSeconds=null], Standing[userId=202, wrongCount=1, solved=true, scoreSeconds=400]]] is not the outcome of any serial order of the same requests:
  Outcome[status=FINISHING, reason=null, winnerUserId=null, forfeitedBy=null, submissions=[SubmissionState[id=187, userId=202, done=true, verdict=WA], SubmissionState[id=188, userId=202, done=true, verdict=AC], SubmissionState[id=189, userId=201, done=false, verdict=null]], participants=[Standing[userId=201, wrongCount=0, solved=false, scoreSeconds=null], Standing[userId=202, wrongCount=1, solved=true, scoreSeconds=400]]]
  Outcome[status=FINISHED, reason=TIME_UP, winnerUserId=202, forfeitedBy=null, submissions=[SubmissionState[id=187, userId=202, done=true, verdict=WA], SubmissionState[id=188, userId=202, done=true, verdict=AC]], participants=[Standing[userId=201, wrongCount=0, solved=false, scoreSeconds=null], Standing[userId=202, wrongCount=1, solved=true, scoreSeconds=400]]]
NOT_EXPECTED: expected Expected[status=FINISHING, reason=null, winnerUserId=null] but was Outcome[status=FINISHED, reason=TIME_UP, winnerUserId=202, forfeitedBy=null, submissions=[SubmissionState[id=187, userId=202, done=true, verdict=WA], SubmissionState[id=188, userId=202, done=true, verdict=AC], SubmissionState[id=189, userId=201, done=false, verdict=null]], participants=[Standing[userId=201, wrongCount=0, solved=false, scoreSeconds=null], Standing[userId=202, wrongCount=1, solved=true, scoreSeconds=400]]]
PREMATURE_FINISH: finished as TIME_UP while [SubmissionState[id=189, userId=201, done=false, verdict=null]] was still being judged
```

### S5 마감 직전 제출, NAIVE_OPTIMISTIC (99/99판)

```
판 0 (경우 0)
NOT_SERIAL: Outcome[status=FINISHED, reason=TIME_UP, winnerUserId=null, forfeitedBy=null, submissions=[SubmissionState[id=104, userId=123, done=false, verdict=null]], participants=[Standing[userId=123, wrongCount=0, solved=false, scoreSeconds=null], Standing[userId=124, wrongCount=0, solved=false, scoreSeconds=null]]] is not the outcome of any serial order of the same requests:
  Outcome[status=FINISHED, reason=TIME_UP, winnerUserId=null, forfeitedBy=null, submissions=[], participants=[Standing[userId=123, wrongCount=0, solved=false, scoreSeconds=null], Standing[userId=124, wrongCount=0, solved=false, scoreSeconds=null]]]
  Outcome[status=FINISHING, reason=null, winnerUserId=null, forfeitedBy=null, submissions=[SubmissionState[id=104, userId=123, done=false, verdict=null]], participants=[Standing[userId=123, wrongCount=0, solved=false, scoreSeconds=null], Standing[userId=124, wrongCount=0, solved=false, scoreSeconds=null]]]
NOT_EXPECTED: expected Expected[status=FINISHING, reason=null, winnerUserId=null] but was Outcome[status=FINISHED, reason=TIME_UP, winnerUserId=null, forfeitedBy=null, submissions=[SubmissionState[id=104, userId=123, done=false, verdict=null]], participants=[Standing[userId=123, wrongCount=0, solved=false, scoreSeconds=null], Standing[userId=124, wrongCount=0, solved=false, scoreSeconds=null]]]
PREMATURE_FINISH: finished as TIME_UP while [SubmissionState[id=104, userId=123, done=false, verdict=null]] was still being judged
```

```
판 1 (경우 1)
NOT_SERIAL: Outcome[status=FINISHED, reason=TIME_UP, winnerUserId=194, forfeitedBy=null, submissions=[SubmissionState[id=175, userId=194, done=true, verdict=WA], SubmissionState[id=176, userId=194, done=true, verdict=AC], SubmissionState[id=177, userId=193, done=false, verdict=null]], participants=[Standing[userId=193, wrongCount=0, solved=false, scoreSeconds=null], Standing[userId=194, wrongCount=1, solved=true, scoreSeconds=400]]] is not the outcome of any serial order of the same requests:
  Outcome[status=FINISHED, reason=TIME_UP, winnerUserId=194, forfeitedBy=null, submissions=[SubmissionState[id=175, userId=194, done=true, verdict=WA], SubmissionState[id=176, userId=194, done=true, verdict=AC]], participants=[Standing[userId=193, wrongCount=0, solved=false, scoreSeconds=null], Standing[userId=194, wrongCount=1, solved=true, scoreSeconds=400]]]
  Outcome[status=FINISHING, reason=null, winnerUserId=null, forfeitedBy=null, submissions=[SubmissionState[id=175, userId=194, done=true, verdict=WA], SubmissionState[id=176, userId=194, done=true, verdict=AC], SubmissionState[id=177, userId=193, done=false, verdict=null]], participants=[Standing[userId=193, wrongCount=0, solved=false, scoreSeconds=null], Standing[userId=194, wrongCount=1, solved=true, scoreSeconds=400]]]
NOT_EXPECTED: expected Expected[status=FINISHING, reason=null, winnerUserId=null] but was Outcome[status=FINISHED, reason=TIME_UP, winnerUserId=194, forfeitedBy=null, submissions=[SubmissionState[id=175, userId=194, done=true, verdict=WA], SubmissionState[id=176, userId=194, done=true, verdict=AC], SubmissionState[id=177, userId=193, done=false, verdict=null]], participants=[Standing[userId=193, wrongCount=0, solved=false, scoreSeconds=null], Standing[userId=194, wrongCount=1, solved=true, scoreSeconds=400]]]
PREMATURE_FINISH: finished as TIME_UP while [SubmissionState[id=177, userId=193, done=false, verdict=null]] was still being judged
```

## 읽는 법

- 상황: S1 동시 정답, S2 정답과 시간 종료 겹침, S3 FINISHING 처리, S4 혼합(두 사람의 기권, 정답, 확인), S5 마감 직전 제출, S6 결과 둘이 겹침(확인도 기권도 없이 채점 결과 둘만). 자세한 것은 `FinishRace`의 설명에 있다. 경우는 판 번호를 3으로 나눈 나머지로 고른다. S1~S3과 S6은 세 가지 경우를 돌아가며 쓴다. S4와 S5는 두 가지 경우인데, 나머지가 1인 판만 두 번째 경우라서 첫 경우가 두 배로 돈다(rounds.csv의 case 열).
- 방법: PESSIMISTIC, CONDITIONAL, OPTIMISTIC은 운영 코드의 방법이다. 아래 셋은 테스트에만 있다. NAIVE_CONDITIONAL은 확인 단계를 뺀 조건부 UPDATE, NAIVE_OPTIMISTIC은 제출이 version을 올리지 않는 낙관적 락, NAIVE_RESULT는 채점 결과가 바꿀 것이 없다고 보면 대결 행을 잡지 않는 조건부 UPDATE다(처음 구현의 CONDITIONAL이 이랬다). NAIVE_OPTIMISTIC은 제출만 다르므로 판 안에 제출이 없는 S1~S4와 S6에서는 OPTIMISTIC과 같은 코드다. NAIVE_RESULT는 결과가 "바꿀 것이 없다"고 볼 수 있는 판(S3의 case 2인 CE와 WA, S6)에서만 CONDITIONAL과 다르게 돈다. 같은 코드인 두 줄의 차이는 재는 데서 생기는 흔들림이다.
- 틀린 끝 상태: 끝 상태(상태, 이유, 승자, 받아들여진 기권, 제출과 판정, 두 사람의 성적)가 같은 일을 어떤 순서로 하나씩 해도 나오지 않는 것이거나, 상황이 바란 끝과 다르거나, 기권이 둘 이상 받아들여졌다.
- 이른 종료: 시간 안에 받은 제출이 채점 중인데 시간 종료(TIME_UP)나 따라잡을 수 없음으로 끝났다.
- 종료 소식 중복: BATTLE_FINISHED가 두 번 이상 나갔다. 소식과 DB가 다름: 끝났는데 소식이 없거나, 끝나지 않았는데 소식이 나갔거나, 소식의 이유·승자·성적이 DB와 다르다.
- 끝(판 수): 마지막 끝 상태별 판 수. S5는 결과가 온 뒤다.
- 판 시간: 장벽이 열린 때부터 마지막 요청이 끝날 때까지. S5는 열어 둔 제출이 커밋될 때까지가 들어 있다(실험이 확인 하나가 대결 행을 기다리기 시작한 것을 보고 커밋한다).
- 요청 시간: 장벽을 지난 뒤 그 요청이 끝날 때까지. 연결 풀(최대 10개)에서 기다린 시간과 잠금을 기다린 시간이 들어 있다. 연결 대기는 Hikari가 연결을 빌려주기까지 기다린 시간(Micrometer의 hikaricp.connections.acquire)의 요청당 평균이다.
- 확인이 끝낸 판: 판 안의 확인이나 판 뒤의 확인이 끝낸 판(표 5). 판 동안 시계가 멈춰 있어서 끝낼 때는 채점 결과나 기권이 만든다. 그러니 확인이 끝냈다면 그 결과가 끝낼 때를 놓친 것이다. 실제로는 최대 1초 뒤에 스케줄러가 끝낸다. 예외는 S5의 NAIVE_CONDITIONAL과 NAIVE_OPTIMISTIC이다. 그 칸은 확인이 시간 안에 받은 제출을 무시하고 이르게 끝낸 것이다(표 1의 이른 종료).
- 누가 끝냈나(표 5): 종료 소식을 보낸 스레드로 가린다. 판의 요청은 종류의 이름을 붙인 스레드에서, 판 뒤의 확인은 따로 이름을 붙인 스레드에서 돈다. S5는 결과가 온 뒤의 것이다. 그 결과는 RabbitMQ의 리스너가 반영하므로 DB로 가린다(결과가 보일 때 이미 끝났으면 그 결과가 끝냈다). 기권 칸에는 낙관적 락의 기권이 규칙이 이미 정한 끝내기를 쓰고 BATTLE_OVER로 답한 판도 든다(이유는 표 1의 끝). 그 밖은 끝나지 않았거나 판의 것이 아닌 스레드가 보낸 판이고 0이어야 한다.
- 행 잠금 대기, 행 잠금 시간: SHOW GLOBAL STATUS의 Innodb_row_lock_waits, Innodb_row_lock_time을 판 앞뒤로 읽어 뺀 값. 데드락은 information_schema.INNODB_METRICS의 lock_deadlocks다. MySQL 전체의 값이지만 스케줄러를 멈춰 두었으므로 판의 요청이 거의 전부다.
- 낙관 충돌·다시 시도·그만둠, 조건부 0행·고침: 끝내기 방법이 센 값(FinishStats). 요청 예외는 예외로 끝난 요청 수, BATTLE_BUSY는 낙관적 락이 시도를 다 써서 409로 답한 기권 수다.
