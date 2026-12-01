import type { SubmissionStatus, Verdict } from '../api/types.ts'

// 제출 결과를 화면에 보여 줄 글자와 색. 결과 상자와 내 제출 목록이 함께 쓴다.

/** 판정을 화면에 보여 줄 이름 */
export const VERDICT_LABELS: Record<Verdict, string> = {
  AC: '맞았습니다',
  WA: '틀렸습니다',
  TLE: '시간 초과',
  MLE: '메모리 초과',
  RE: '런타임 에러',
  CE: '컴파일 에러',
  SYSTEM_ERROR: '채점 오류',
}

/** 제출 상태를 화면에 보여 줄 이름. 채점이 끝나면 보통 판정 이름을 대신 보여 준다. */
export const STATUS_LABELS: Record<SubmissionStatus, string> = {
  PENDING: '채점 대기 중',
  JUDGING: '채점 중',
  DONE: '채점 끝',
}

/**
 * 판정의 색을 정하는 CSS 클래스. 맞았으면 초록, 틀렸으면 빨강이다.
 * 채점 오류(SYSTEM_ERROR)는 내 코드 탓이 아니므로 주황으로 따로 보여 준다.
 */
export function verdictClassName(verdict: Verdict): string {
  if (verdict === 'AC') {
    return 'verdict-ac'
  }
  return verdict === 'SYSTEM_ERROR' ? 'verdict-error' : 'verdict-fail'
}

/** 테스트 이름 "07" → "7번 테스트". 앞에 붙은 0은 뺀다. */
export function testCaseLabel(failedCase: string): string {
  return `${failedCase.replace(/^0+(?=\d)/, '')}번 테스트`
}

const dateTimeFormat = new Intl.DateTimeFormat('ko-KR', {
  month: 'numeric',
  day: 'numeric',
  hour: 'numeric',
  minute: '2-digit',
  second: '2-digit',
})

/** 서버가 보낸 UTC 시각을 이 컴퓨터의 시간대로 "12. 1. 오후 9:03:07"처럼 바꾼다. */
export function formatDateTime(iso: string): string {
  return dateTimeFormat.format(new Date(iso))
}
