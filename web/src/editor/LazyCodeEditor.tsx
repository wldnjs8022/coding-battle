import { lazy, Suspense } from 'react'
import { loadCodeEditor } from './loadCodeEditor.ts'

// Monaco는 몇 MB나 돼서 편집기가 처음 그려질 때 따로 받는다. 받는 동안에는 Suspense의 fallback을 보여 준다.
// 받지 못하면(예: 화면을 열어 둔 채 다시 빌드해서 파일 이름이 바뀌었다) lazy가 던지는 에러가 앱 전체를 지워 빈 화면이
// 된다. 그래서 편집기 자리에만 안내 문구를 보여 준다. 머리글과 문제 본문은 그대로 남는다.
const CodeEditor = lazy(() =>
  loadCodeEditor().catch((error: unknown) => {
    console.error(error)
    return { default: EditorLoadFailed }
  }),
)

function EditorLoadFailed() {
  return (
    <p className="editor-loading" role="alert">
      편집기를 불러오지 못했어요. 새로고침해 주세요.
    </p>
  )
}

interface LazyCodeEditorProps {
  value: string
  onChange: (value: string) => void
}

/** 문제 화면과 대결 화면의 Java 코드 편집기. 부모 요소의 크기를 꽉 채우므로 부모(.code-editor)에 높이를 정해 줘야 한다. */
export function LazyCodeEditor({ value, onChange }: LazyCodeEditorProps) {
  return (
    <Suspense fallback={<p className="editor-loading">편집기를 불러오는 중…</p>}>
      <CodeEditor value={value} onChange={onChange} />
    </Suspense>
  )
}
