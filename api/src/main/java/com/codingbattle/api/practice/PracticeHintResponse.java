package com.codingbattle.api.practice;

/**
 * 연습 화면에서 연 글 힌트 하나(web/src/api/types.ts의 PracticeHint). 대결의 힌트(battle.BattleHint)와 달리 벌점이 없어서
 * 단계와 본문만 있다.
 *
 * @param level 1부터 시작하는 단계
 * @param text  힌트 본문(마크다운). 문제에 저장된 그대로다
 */
public record PracticeHintResponse(int level, String text) {
}
