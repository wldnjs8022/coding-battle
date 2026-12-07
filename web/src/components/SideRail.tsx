import { type FocusEvent, type KeyboardEvent, type ReactNode, type RefObject, useId, useLayoutEffect, useRef } from 'react'
import { IconChevronDown, IconChevronLeft } from './icons.tsx'

/** 오른쪽 패널의 칸 하나 */
export interface RailSection {
  /** 짧은 영문 id(예: 'ai', 'history'). expanded의 키이고 DOM id에도 쓴다. */
  id: string
  /** 칸 이름(예: "AI 힌트") */
  label: string
  /** icons.tsx의 아이콘. 크기는 패널이 CSS로 맞춘다. */
  icon: ReactNode
  /** 눈으로 보는 짧은 배지(예: "+10", "3") */
  badge?: string
  /** 배지를 말로 푼 한 줄(예: "받음, 벌점 +10분"). 펼친 패널의 요약 줄이고, 버튼 이름에 덧붙는다. 없으면 badge를 붙인다. */
  badgeLabel?: string
  /** 아이콘 칸과 배지의 색. 기본 neutral */
  tone?: 'violet' | 'amber' | 'neutral'
  /** 칸 내용. 패널이 열려 있고 이 칸을 펼쳤을 때만 부른다. 라이브 영역(role=status, aria-live)을 넣지 않는다. */
  render: () => ReactNode
}

export interface SideRailProps {
  /** 패널 이름(aside의 aria-label, 열린 패널 맨 위의 글). 예: "AI 힌트와 기록" */
  label: string
  sections: RailSection[]
  /** 패널이 열려 있는가 */
  open: boolean
  /** 칸 id별로 펼쳐 두었는가 */
  expanded: Record<string, boolean>
  /** 패널을 열고 그 칸을 펼친다(이미 펼쳐 있으면 그대로 둔다). 접힌 줄의 칸 버튼이 부른다. */
  onOpenSection(id: string): void
  /** 그 칸을 펼치거나 접는다(패널이 열려 있을 때 칸 머리 버튼이 부른다). */
  onToggleSection(id: string): void
  /** 패널을 닫는다("패널 접기", 패널 안에서 Esc) */
  onClose(): void
  /** 패널을 연다("패널 펼치기") */
  onOpen(): void
}

/**
 * 오른쪽에 붙는 접이식 패널. 문제 화면(힌트, 내 제출)과 대결 화면(AI 힌트, 벌점 내역, 기록)이 함께 쓴다.
 * 상태는 부모가 가진다(open, expanded). 부모는 이 컴포넌트를 늘 그려 두고, 칸 내용은 render()로 넘긴다.
 *
 * - 닫힘: 칸마다 아이콘 버튼 하나(aria-expanded="false")와 맨 아래 "패널 펼치기" 버튼.
 *   넓은 화면(64rem 이상, 40rem 이상 높이)에서는 52px 세로 줄, 그보다 작으면 일 칸 아래의 가로 버튼 줄이다.
 * - 열림: 맨 위 "패널 접기"(aria-expanded="true"), 그 아래 칸마다 <h2> 안의 버튼(aria-expanded, aria-controls)과,
 *   펼친 칸만 그리는 내용. 넓은 화면에서는 320px 세로 패널(창이 80rem보다 좁으면 280px), 그보다 작으면 일 칸 아래에
 *   쌓인다(같은 DOM, CSS만 다르다). 좁은 화면의 접힌 버튼 줄은 36rem 미만에서 같은 너비의 두 칸 grid가 된다.
 * - 포커스: 접힌 줄의 버튼으로 열면(그 버튼이 사라지므로) 펼친 칸의 머리 버튼(또는 "패널 접기")으로 옮긴다.
 *   패널 안에 포커스가 있을 때 닫히면 그 칸의 접힌 줄 버튼(칸 밖이었으면 "패널 펼치기")으로 옮긴다.
 *   포커스가 다른 곳(편집기 등)에 있으면 옮기지 않는다.
 * - 너비 변화만 움직인다(움직임을 줄이도록 설정했으면 바로 바뀐다, styles/shell.css).
 */
export function SideRail({
  label,
  sections,
  open,
  expanded,
  onOpenSection,
  onToggleSection,
  onClose,
  onOpen,
}: SideRailProps) {
  const baseId = useId()
  const panelId = `${baseId}-panel`
  const expandRef = useRef<HTMLButtonElement>(null)
  const collapseRef = useRef<HTMLButtonElement>(null)
  const stripButtons = useRef(new Map<string, HTMLButtonElement>())
  const sectionToggles = useRef(new Map<string, HTMLButtonElement>())
  // 열린 패널 안에 포커스가 있으면 어느 칸인지 적어 둔다(null = 칸 밖, 예: "패널 접기"). 패널 밖으로 나가면 지운다.
  const focusInPanel = useRef<{ section: string | null } | null>(null)
  // 접힌 줄의 버튼으로 열었을 때, 열린 뒤 포커스를 줄 칸(null = "패널 접기")
  const focusAfterOpen = useRef<{ section: string | null } | null>(null)
  const wasOpen = useRef(open)

  // 열고 닫을 때 사라진 버튼에 있던 포커스를 옮긴다. DOM이 바뀐 직후(그리기 전)에 옮겨야 깜빡이지 않는다.
  // StrictMode가 처음에 효과를 두 번 돌려도 wasOpen이 같으므로 아무것도 하지 않는다.
  useLayoutEffect(() => {
    if (wasOpen.current === open) {
      return
    }
    wasOpen.current = open
    // 포커스가 있던 요소가 방금 사라졌으면 body로 가 있다. 그때만 옮긴다.
    const active = document.activeElement
    const focusLost = active === null || active === document.body
    if (open) {
      const target = focusAfterOpen.current
      focusAfterOpen.current = null
      if (target !== null && focusLost) {
        const toggle = target.section === null ? undefined : sectionToggles.current.get(target.section)
        ;(toggle ?? collapseRef.current)?.focus()
      }
    } else {
      const from = focusInPanel.current
      focusInPanel.current = null
      focusAfterOpen.current = null
      if (from !== null && focusLost) {
        const stripButton = from.section === null ? undefined : stripButtons.current.get(from.section)
        ;(stripButton ?? expandRef.current)?.focus()
      }
    }
  }, [open])

  function trackFocus(event: FocusEvent<HTMLDivElement>) {
    const section = event.target instanceof Element ? event.target.closest<HTMLElement>('[data-rail-section]') : null
    focusInPanel.current = { section: section?.dataset.railSection ?? null }
  }

  function trackBlur(event: FocusEvent<HTMLDivElement>) {
    // 패널 밖의 다른 요소로 옮겨 갔을 때만 지운다. relatedTarget이 null이면(창을 떠남, 요소가 사라짐) 그대로 둔다.
    const next = event.relatedTarget
    if (next instanceof Node && !event.currentTarget.contains(next)) {
      focusInPanel.current = null
    }
  }

  function closeOnEscape(event: KeyboardEvent<HTMLDivElement>) {
    if (event.key !== 'Escape' || event.defaultPrevented || event.nativeEvent.isComposing) {
      return
    }
    event.preventDefault()
    onClose()
  }

  return (
    <aside className={open ? 'side-rail is-open' : 'side-rail'} aria-label={label}>
      {open ? (
        <div className="side-rail-panel" id={panelId} onFocus={trackFocus} onBlur={trackBlur} onKeyDown={closeOnEscape}>
          <div className="side-rail-top">
            <span className="side-rail-title">{label}</span>
            <button
              ref={collapseRef}
              type="button"
              className="side-rail-collapse"
              aria-expanded="true"
              aria-controls={panelId}
              onClick={() => onClose()}
            >
              패널 접기
            </button>
          </div>
          <div className="side-rail-sections">
            {sections.map((section) => {
              const isExpanded = expanded[section.id] === true
              const bodyId = `${baseId}-${section.id}`
              return (
                <div
                  key={section.id}
                  className={`side-rail-section tone-${section.tone ?? 'neutral'}`}
                  data-rail-section={section.id}
                >
                  <h2 className="side-rail-heading">
                    <button
                      ref={keepIn(sectionToggles, section.id)}
                      type="button"
                      className="side-rail-toggle"
                      aria-expanded={isExpanded}
                      aria-controls={bodyId}
                      aria-label={`${section.label}${nameSuffix(section)}`}
                      onClick={() => onToggleSection(section.id)}
                    >
                      {/* 버튼 이름은 aria-label(이름 + 배지 설명)이다. 펼침 상태는 aria-expanded가 알리므로
                          눈으로 보는 배지, 요약, "펼치기"/"접기"는 화면 읽기 프로그램에서 숨긴다(두 번 읽지 않게). */}
                      <span className="icon-tile side-rail-tile">{section.icon}</span>
                      <span className="side-rail-text">
                        <span className="side-rail-label">
                          {section.label}
                          {section.badge !== undefined && (
                            <span className="side-rail-badge" aria-hidden="true">
                              {section.badge}
                            </span>
                          )}
                        </span>
                        {section.badgeLabel !== undefined && (
                          <span className="side-rail-summary" aria-hidden="true">
                            {section.badgeLabel}
                          </span>
                        )}
                      </span>
                      <span className="side-rail-state" aria-hidden="true">
                        {isExpanded ? '접기' : '펼치기'}
                        <IconChevronDown size={14} />
                      </span>
                    </button>
                  </h2>
                  {isExpanded && (
                    <div className="side-rail-body" id={bodyId}>
                      {section.render()}
                    </div>
                  )}
                </div>
              )
            })}
          </div>
        </div>
      ) : (
        <div className="side-rail-strip">
          {sections.map((section) => (
            <button
              key={section.id}
              ref={keepIn(stripButtons, section.id)}
              type="button"
              className={`side-rail-strip-button tone-${section.tone ?? 'neutral'}`}
              aria-label={`${section.label} 펼치기${nameSuffix(section)}`}
              aria-expanded="false"
              aria-controls={panelId}
              onClick={() => {
                focusAfterOpen.current = { section: section.id }
                onOpenSection(section.id)
              }}
            >
              {section.icon}
              <span className="side-rail-strip-label">{section.label}</span>
              {section.badge !== undefined && (
                <span className="side-rail-badge" aria-hidden="true">
                  {section.badge}
                </span>
              )}
            </button>
          ))}
          <button
            ref={expandRef}
            type="button"
            className="side-rail-strip-button side-rail-expand"
            aria-label="패널 펼치기"
            aria-expanded="false"
            aria-controls={panelId}
            onClick={() => {
              focusAfterOpen.current = { section: null }
              onOpen()
            }}
          >
            <IconChevronLeft className="side-rail-when-column" />
            <IconChevronDown className="side-rail-when-stacked" />
            <span className="side-rail-when-stacked">펼치기</span>
          </button>
        </div>
      )}
    </aside>
  )
}

/** 버튼 이름에 덧붙일 배지 설명. ", 받음, 벌점 +10분" 또는 ", 3" */
function nameSuffix(section: RailSection): string {
  if (section.badgeLabel !== undefined) {
    return `, ${section.badgeLabel}`
  }
  return section.badge !== undefined ? `, ${section.badge}` : ''
}

/** 칸 id로 버튼 요소를 찾을 수 있게 Map에 넣어 두는 ref. 요소가 빠지면 지운다(Map은 렌더 밖, ref 콜백 안에서만 읽는다). */
function keepIn(mapRef: RefObject<Map<string, HTMLButtonElement>>, id: string) {
  return (element: HTMLButtonElement | null) => {
    if (element === null) {
      return undefined
    }
    const map = mapRef.current
    map.set(id, element)
    return () => {
      if (map.get(id) === element) {
        map.delete(id)
      }
    }
  }
}
