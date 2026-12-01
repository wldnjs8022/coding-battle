-- V1의 problems.slug는 테이블 기본 콜레이션(utf8mb4_0900_ai_ci)을 따라 대소문자와 악센트를 무시했다.
-- 그래서 /api/problems/SUM-TWO나 /api/problems/sùm-two도 sum-two를 찾았다. slug는 주소에 쓰는 식별자라서
-- 글자 그대로 비교해야 한다. utf8mb4_0900_bin은 문자 코드 그대로 비교한다.
-- 이미 실행된 V1은 고치지 않는다. 고치면 Flyway가 체크섬이 달라졌다며 애플리케이션 시작을 막는다.
ALTER TABLE problems
    MODIFY slug VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL;
