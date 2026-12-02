package com.codingbattle.api.battle;

import jakarta.validation.constraints.NotBlank;

/**
 * 방 들어가기 요청(POST /api/battles/join).
 *
 * @param inviteCode 6자리 초대 코드. 대소문자를 가리지 않고, 앞뒤 공백은 지운다
 */
public record JoinBattleRequest(@NotBlank(message = "초대 코드를 입력해 주세요.") String inviteCode) {
}
