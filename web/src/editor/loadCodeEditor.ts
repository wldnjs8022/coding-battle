/**
 * 편집기(Monaco) 청크를 받는다. 여러 번 불러도 브라우저는 같은 모듈을 한 번만 받는다.
 * LazyCodeEditor가 쓰고, 대결 화면은 카운트다운 동안 미리 불러 둔다. 그러면 시작하자마자 편집기가 뜬다.
 */
export function loadCodeEditor() {
  return import('./CodeEditor.tsx')
}

/** 편집기 청크를 미리 받아 둔다. 실패해도 여기서는 조용히 넘어가고, 편집기를 그릴 때 LazyCodeEditor가 안내한다. */
export function preloadCodeEditor() {
  loadCodeEditor().catch(() => {})
}
