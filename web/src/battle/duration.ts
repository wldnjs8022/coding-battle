/** 벌점 같은 길이를 "3분", "1분 30초", "45초"처럼. */
export function formatDuration(totalSeconds: number): string {
  const minutes = Math.floor(totalSeconds / 60)
  const seconds = totalSeconds % 60
  if (minutes === 0) {
    return `${seconds}초`
  }
  return seconds === 0 ? `${minutes}분` : `${minutes}분 ${seconds}초`
}
