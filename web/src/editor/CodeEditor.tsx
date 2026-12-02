// Monaco(VS Code의 편집기)를 붙이는 곳. Monaco를 직접 다루는 코드는 이 파일에만 둔다.
//
// @monaco-editor/react는 따로 설정하지 않으면 Monaco를 인터넷의 CDN에서 내려받는다.
// 이 앱은 인터넷 없이도 돌아가야 하므로, npm으로 설치한 monaco-editor를 Vite가 앱과 함께 묶게 하고
// loader.config({ monaco })로 그것을 쓰라고 알려 준다. 그러면 CDN에 아무 요청도 하지 않는다.
// (loader.config는 편집기가 처음 그려지기 전에 불려야 한다. 그래서 @monaco-editor/react는 이 파일에서만 쓴다)
//
// Monaco는 몇 MB나 되므로 LazyCodeEditor.tsx가 lazy()로 불러온다(문제 화면, 대결 화면). 로그인, 문제 목록, 대결 로비
// 화면은 이 파일을 받지 않는다.

// Monaco 안의 글자(오른쪽 클릭 메뉴, 찾기 창, 화면 읽기 프로그램 안내 등)를 한국어로 바꾼다.
// Monaco 모듈은 처음 실행될 때 이 번역을 읽으므로 다른 Monaco import보다 먼저 둔다.
import 'monaco-editor/nls/lang/ko'
import { Editor, loader } from '@monaco-editor/react'
import * as monaco from 'monaco-editor/editor'
// 'monaco-editor'를 통째로 가져오면 언어 80여 개가 함께 묶인다. 편집 기능(찾기, 접기, 자동 완성 등)과 Java만 넣는다.
import 'monaco-editor/features/register.all'
import 'monaco-editor/languages/definitions/java/register'
// 단어 자동 완성 같은 무거운 계산은 Web Worker에서 돈다. ?worker를 붙이면 Vite가 워커용 파일을 따로 만들어 준다.
import EditorWorker from 'monaco-editor/editor/editor.worker?worker'
import { useSyncExternalStore } from 'react'

self.MonacoEnvironment = {
  getWorker: () => new EditorWorker(),
}
loader.config({ monaco })

// 편집기 색은 운영체제의 밝은/어두운 테마를 따른다. 테마가 바뀌면 바로 다시 그린다.
const darkQuery = window.matchMedia('(prefers-color-scheme: dark)')

function subscribeToColorScheme(onChange: () => void) {
  darkQuery.addEventListener('change', onChange)
  return () => darkQuery.removeEventListener('change', onChange)
}

function prefersDark() {
  return darkQuery.matches
}

// 렌더할 때마다 새 객체를 만들면 편집기가 옵션을 매번 다시 적용하므로 밖에 한 번만 만든다.
const OPTIONS: monaco.editor.IStandaloneEditorConstructionOptions = {
  ariaLabel: 'Java 코드 편집기',
  fontSize: 14,
  tabSize: 4,
  insertSpaces: true,
  minimap: { enabled: false },
  scrollBeyondLastLine: false,
  padding: { top: 12, bottom: 12 },
  // 자동 완성 목록 같은 팝업이 편집기 테두리에 잘리지 않게 한다.
  fixedOverflowWidgets: true,
}

interface CodeEditorProps {
  value: string
  onChange: (value: string) => void
}

/** Java 코드 편집기. 부모 요소의 크기를 꽉 채우므로 부모에 높이를 정해 줘야 한다. */
export default function CodeEditor({ value, onChange }: CodeEditorProps) {
  const dark = useSyncExternalStore(subscribeToColorScheme, prefersDark)

  // Monaco는 테마 색(CSS 변수)을 .monaco-editor와 .monaco-component 요소에만 정해 둔다. 오른쪽 클릭 메뉴는
  // .monaco-editor 바깥(편집기를 담은 div 안의 Shadow DOM)에 그려지므로, 그 div에 monaco-component를 붙여 주지
  // 않으면 메뉴가 색을 받지 못해 배경이 투명해지고 글자가 코드 위에 겹친다.
  return (
    <Editor
      className="monaco-component"
      language="java"
      value={value}
      onChange={(next) => onChange(next ?? '')}
      theme={dark ? 'vs-dark' : 'vs'}
      options={OPTIONS}
      loading="편집기를 불러오는 중…"
    />
  )
}
