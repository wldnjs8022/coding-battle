interface ProblemLimitsProps {
  timeLimitMs: number
  memoryMb: number
}

/**
 * 시간 제한과 메모리 제한을 칩 두 개로 보여 준다: "시간 제한 2초", "메모리 제한 256MB".
 * 문제 화면과 대결 화면의 문제 판, 문제 목록이 함께 쓴다(styles/practice.css의 .limits).
 * 문제 목록은 머리 줄(시간 제한 · 메모리)이 칸 이름을 보여 주므로 칩 안의 이름(.limit-label)을 눈에서만 숨긴다.
 * 화면 읽기 프로그램은 어디서나 "시간 제한 2초 메모리 제한 256MB"까지 읽는다(칩 사이의 띄어쓰기도 그래서 둔다).
 */
export function ProblemLimits({ timeLimitMs, memoryMb }: ProblemLimitsProps) {
  return (
    <span className="limits">
      <span className="chip limit-chip">
        <span className="limit-label">시간 제한</span> {timeLimitMs / 1000}초
      </span>{' '}
      <span className="chip limit-chip">
        <span className="limit-label">메모리 제한</span> {memoryMb}MB
      </span>
    </span>
  )
}
