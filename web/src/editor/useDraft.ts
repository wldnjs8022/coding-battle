import { useState } from 'react'

// 문제마다 쓰던 코드(초안)를 localStorage에 저장한다. 새로고침하거나 다른 화면에 갔다 와도 남는다.
// localStorage는 이 브라우저의 모든 탭이 함께 쓰는데, 로그인은 탭마다 따로라서(sessionStorage) 탭 두 개에
// 서로 다른 닉네임으로 로그인할 수 있다. 그래서 초안은 닉네임별로 나눠 저장한다(coding-battle.draft.<닉네임>.<slug>).
// 같은 닉네임으로 같은 문제를 두 탭에서 고치면 마지막에 고친 쪽이 남는다.
//
// 마지막으로 제출했거나 내 제출에서 불러온 코드도 옆에 적어 둔다(coding-battle.saved.<닉네임>.<slug>). 편집기의 코드가
// 이것과 같으면 이미 제출 기록에 남아 있는 코드라서, 다른 제출의 코드로 바꿀 때 묻지 않아도 된다(ProblemWorkspace).
//
// 대결에서 쓰는 코드는 대결마다 따로 둔다(coding-battle.battle-draft.<닉네임>.<대결 id>). 문제별 초안을 같이 쓰면
// 연습하던 문제가 대결에 나왔을 때 연습하던 코드로 시작하게 된다.

const KEY_PREFIX = 'coding-battle.draft.'
const SAVED_KEY_PREFIX = 'coding-battle.saved.'
const BATTLE_KEY_PREFIX = 'coding-battle.battle-draft.'

/** 초안이 없을 때 편집기에 넣어 주는 코드 */
export const STARTER_CODE = `import java.io.*;
import java.util.*;

public class Main {
    public static void main(String[] args) throws IOException {
        BufferedReader br = new BufferedReader(new InputStreamReader(System.in));
        // 여기에 풀이를 작성하세요.
    }
}
`

function readDraft(key: string): string | null {
  try {
    return localStorage.getItem(key)
  } catch {
    // 브라우저가 저장소를 막은 경우. 초안 없이 시작한다.
    return null
  }
}

function writeDraft(key: string, code: string) {
  try {
    localStorage.setItem(key, code)
  } catch {
    // 저장소가 막혔거나 가득 찼다. 편집은 그대로 되고, 새로고침하면 초안이 사라질 뿐이다.
  }
}

/** nickname 사용자가 slug 문제에 마지막으로 제출했거나 불러온 코드. 없으면(또는 저장소가 막혔으면) null */
export function readSavedCode(nickname: string, slug: string): string | null {
  return readDraft(`${SAVED_KEY_PREFIX}${nickname}.${slug}`)
}

/** 제출했거나 불러온 코드를 적어 둔다. 저장소가 막혔으면 이 화면에서만 기억한다. */
export function writeSavedCode(nickname: string, slug: string, code: string) {
  writeDraft(`${SAVED_KEY_PREFIX}${nickname}.${slug}`, code)
}

/**
 * nickname 사용자가 slug 문제에 쓰던 코드와, 코드를 바꾸면서 초안으로 저장하는 함수를 돌려준다.
 * slug마다 새로 마운트해서 써야 한다(key={slug}). 같은 컴포넌트에서 slug만 바뀌면 이전 문제의 코드가 남는다.
 */
export function useDraft(nickname: string, slug: string): [string, (code: string) => void] {
  return useStoredCode(`${KEY_PREFIX}${nickname}.${slug}`)
}

/** useDraft와 같지만 대결 하나에 쓰는 코드를 저장한다. 대결마다 새로 마운트해서 써야 한다(key={battleId}). */
export function useBattleDraft(nickname: string, battleId: number): [string, (code: string) => void] {
  return useStoredCode(`${BATTLE_KEY_PREFIX}${nickname}.${battleId}`)
}

function useStoredCode(key: string): [string, (code: string) => void] {
  const [code, setCode] = useState(() => readDraft(key) ?? STARTER_CODE)

  function changeCode(next: string) {
    setCode(next)
    writeDraft(key, next)
  }

  return [code, changeCode]
}
