interface ProblemLimitsProps {
  timeLimitMs: number
  memoryMb: number
}

/** "시간 제한 2초 · 메모리 제한 256MB" */
export function ProblemLimits({ timeLimitMs, memoryMb }: ProblemLimitsProps) {
  return (
    <span className="limits">
      시간 제한 {timeLimitMs / 1000}초 · 메모리 제한 {memoryMb}MB
    </span>
  )
}
