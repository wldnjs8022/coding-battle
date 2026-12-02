import { type RefObject, useEffect } from 'react'

/**
 * 대결 방은 상태에 따라 화면 전체가 바뀐다(대기 → 카운트다운 → 대결 → 결과). 바뀌면서 앞 화면에서 누르던 버튼이
 * 사라지면 포커스가 페이지 맨 앞(body)으로 튄다. 그러면 키보드나 화면 읽기 프로그램을 쓰는 사람은 어디에 있는지 잃는다.
 * 그래서 새 화면이 나타날 때 포커스가 갈 곳을 잃었으면 그 화면의 제목(tabIndex={-1})으로 옮긴다. 편집기처럼 다른 곳에
 * 포커스가 있으면 건드리지 않는다.
 */
export function useFocusIfLost(ref: RefObject<HTMLElement | null>) {
  useEffect(() => {
    const active = document.activeElement
    if (active === null || active === document.body) {
      ref.current?.focus()
    }
  }, [ref])
}
