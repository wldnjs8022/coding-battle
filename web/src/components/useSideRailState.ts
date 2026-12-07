import { useCallback, useState } from 'react'

/** SideRail에 그대로 넘기는 상태와 처리기({...rail}). */
export interface SideRailState {
  open: boolean
  expanded: Record<string, boolean>
  onOpenSection(id: string): void
  onToggleSection(id: string): void
  onClose(): void
  onOpen(): void
}

/**
 * SideRail(오른쪽 패널)의 열림과 칸 펼침 상태. 처음에는 닫혀 있고 모든 칸이 접혀 있다.
 * 쓰지 않고 직접 상태를 두어도 된다. 이것을 쓰면 onOpenSection이 "열고 그 칸을 펼친다(접지는 않는다)"로 맞춰진다.
 * 부모가 코드에서 열 때(예: AI 힌트가 도착하면 AI 칸을 연다)도 onOpenSection(id)을 부르면 된다.
 * 처리기는 렌더마다 같은 함수다(useCallback).
 */
export function useSideRailState(): SideRailState {
  const [open, setOpen] = useState(false)
  const [expanded, setExpanded] = useState<Record<string, boolean>>({})

  const onOpenSection = useCallback((id: string) => {
    setOpen(true)
    setExpanded((previous) => (previous[id] === true ? previous : { ...previous, [id]: true }))
  }, [])
  const onToggleSection = useCallback((id: string) => {
    setExpanded((previous) => ({ ...previous, [id]: previous[id] !== true }))
  }, [])
  const onClose = useCallback(() => setOpen(false), [])
  const onOpen = useCallback(() => setOpen(true), [])

  return { open, expanded, onOpenSection, onToggleSection, onClose, onOpen }
}
