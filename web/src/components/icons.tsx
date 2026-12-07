// 화면에 쓰는 작은 선 아이콘. 인터넷에서 받지 않도록(앱이 인터넷 없이 돌아가야 한다) SVG를 직접 그린다.
// 모두 장식이라 aria-hidden이다. 버튼이나 링크의 이름은 옆의 글자나 aria-label로 준다.
// 색은 글자 색(currentColor)을 따른다. 부모에서 color로 바꾼다.

import type { ReactNode } from 'react'

export interface IconProps {
  /** 한 변의 픽셀 크기. 기본 16 */
  size?: number
  /** 선 굵기. 기본 2 */
  strokeWidth?: number
  className?: string
}

function Svg({ size = 16, strokeWidth = 2, className, children }: IconProps & { children: ReactNode }) {
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth={strokeWidth}
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
      focusable="false"
      className={className}
    >
      {children}
    </svg>
  )
}

/** 로고 `</>` (코드 꺾쇠). Main.java 탭에도 쓴다. */
export function IconLogo(props: IconProps) {
  return (
    <Svg {...props}>
      <path d="M8 6l-5 6 5 6M16 6l5 6-5 6" />
    </Svg>
  )
}

/** 문제(문서) */
export function IconProblem(props: IconProps) {
  return (
    <Svg {...props}>
      <path d="M7 3h7l5 5v13H7z" />
      <path d="M14 3v5h5" />
    </Svg>
  )
}

/** 대결(번개) */
export function IconBattle(props: IconProps) {
  return (
    <Svg {...props}>
      <path d="M13 3L5 14h6l-1 7 8-11h-6z" />
    </Svg>
  )
}

/** AI(반짝임) */
export function IconSparkle(props: IconProps) {
  return (
    <Svg {...props}>
      <path d="M12 3l2.5 6.5L21 12l-6.5 2.5L12 21l-2.5-6.5L3 12l6.5-2.5z" />
    </Svg>
  )
}

/** 시계(남은 시간, 벌점) */
export function IconClock(props: IconProps) {
  return (
    <Svg {...props}>
      <circle cx="12" cy="12" r="8" />
      <path d="M12 8v4l3 2" />
    </Svg>
  )
}

/** 목록(제출 기록) */
export function IconList(props: IconProps) {
  return (
    <Svg {...props}>
      <path d="M4 6h16M4 12h16M4 18h10" />
    </Svg>
  )
}

/** 전구(연습 화면의 글 힌트) */
export function IconBulb(props: IconProps) {
  return (
    <Svg {...props}>
      <path d="M8 13.5a6 6 0 1 1 8 0c-.8.7-1 1.6-1 2.5v1H9v-1c0-.9-.2-1.8-1-2.5z" />
      <path d="M10 20.5h4" />
    </Svg>
  )
}

export function IconChevronLeft(props: IconProps) {
  return (
    <Svg {...props}>
      <path d="M15 6l-6 6 6 6" />
    </Svg>
  )
}

export function IconChevronRight(props: IconProps) {
  return (
    <Svg {...props}>
      <path d="M9 6l6 6-6 6" />
    </Svg>
  )
}

export function IconChevronDown(props: IconProps) {
  return (
    <Svg {...props}>
      <path d="M6 9l6 6 6-6" />
    </Svg>
  )
}

/** 복사(겹친 네모) */
export function IconCopy(props: IconProps) {
  return (
    <Svg {...props}>
      <rect x="9" y="9" width="11" height="11" rx="2" />
      <path d="M5 15V6a2 2 0 0 1 2-2h9" />
    </Svg>
  )
}

/** 사람 한 명 */
export function IconUser(props: IconProps) {
  return (
    <Svg {...props}>
      <circle cx="12" cy="8" r="4" />
      <path d="M4 21a8 8 0 0 1 16 0" />
    </Svg>
  )
}

/** 체크(저장됨, 맞았습니다, 준비 완료) */
export function IconCheck(props: IconProps) {
  return (
    <Svg {...props}>
      <path d="M5 12l5 5 9-10" />
    </Svg>
  )
}

/** 엑스(졌어요, 틀렸습니다) */
export function IconClose(props: IconProps) {
  return (
    <Svg {...props}>
      <path d="M6 6l12 12M18 6L6 18" />
    </Svg>
  )
}

/** 트로피(이겼어요) */
export function IconTrophy(props: IconProps) {
  return (
    <Svg {...props}>
      <path d="M8 4h8v5a4 4 0 0 1-8 0z" />
      <path d="M8 6H5v1a3 3 0 0 0 3 3M16 6h3v1a3 3 0 0 1-3 3" />
      <path d="M12 13v4M8 20h8M10 17h4" />
    </Svg>
  )
}

/** 경고 세모(급함, 안내) */
export function IconAlert(props: IconProps) {
  return (
    <Svg {...props}>
      <path d="M12 4l9 16H3z" />
      <path d="M12 10v4M12 17v.5" />
    </Svg>
  )
}

/** 깃발(기권) */
export function IconFlag(props: IconProps) {
  return (
    <Svg {...props}>
      <path d="M5 21V4M5 4h11l-2 4 2 4H5" />
    </Svg>
  )
}

/** 같음(비겼어요) */
export function IconEqual(props: IconProps) {
  return (
    <Svg {...props}>
      <path d="M5 9h14M5 15h14" />
    </Svg>
  )
}
