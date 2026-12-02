package com.codingbattle.api.battle;

import org.jspecify.annotations.Nullable;

/**
 * 방 만들기 요청(POST /api/battles).
 *
 * @param problemSlug 대결할 문제. null이거나 아예 없으면 서버가 무작위로 고른다
 */
public record CreateBattleRequest(@Nullable String problemSlug) {
}
