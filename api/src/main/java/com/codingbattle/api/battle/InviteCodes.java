package com.codingbattle.api.battle;

import java.security.SecureRandom;
import java.util.Locale;
import java.util.function.Function;
import java.util.random.RandomGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;

/**
 * 6자리 초대 코드를 만든다. 상대가 보고 따라 치는 코드라서 헷갈리는 글자(숫자 0과 영문 O, 숫자 1과 영문 I)를 뺀 32글자만
 * 쓴다. 32^6은 약 10억 7천만 가지다.
 *
 * <p>코드를 맞혀 남의 방에 들어가는 것을 어렵게 하려고 예측할 수 없는 난수(SecureRandom)로 고른다. 같은 코드가 이미 있을
 * 수 있으므로 미리 확인하지 않고 일단 넣어 본 뒤, battles의 UNIQUE 키에 걸리면 새 코드로 다시 넣는다. 미리 확인하는 방법은
 * 확인과 넣기 사이에 다른 요청이 같은 코드를 넣을 수 있어서 어차피 UNIQUE 키가 필요하다.
 */
final class InviteCodes {

    private static final Logger log = LoggerFactory.getLogger(InviteCodes.class);

    static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    static final int LENGTH = 6;

    /**
     * 이만큼 연달아 겹치면 포기한다. 방이 만 개 있어도 새 코드가 겹칠 확률은 10만분의 1쯤이라 다섯 번 연달아 겹칠 일은
     * 사실상 없다.
     */
    static final int MAX_ATTEMPTS = 5;

    private final RandomGenerator random;

    InviteCodes() {
        this(new SecureRandom());
    }

    InviteCodes(RandomGenerator random) {
        this.random = random;
    }

    /** 새 코드 하나. */
    String next() {
        StringBuilder code = new StringBuilder(LENGTH);
        for (int i = 0; i < LENGTH; i++) {
            code.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return code.toString();
    }

    /**
     * 새 코드로 insert를 부른다. 코드가 이미 있어 {@link DuplicateKeyException}이 나면 다른 코드로 다시 부르고,
     * {@value #MAX_ATTEMPTS}번 모두 겹치면 마지막 예외를 그대로 던진다.
     *
     * @param insert 코드를 받아 행을 넣고 그 결과(예: 새 행의 id)를 돌려준다
     */
    <T> T insertUnique(Function<String, T> insert) {
        for (int attempt = 1; ; attempt++) {
            String code = next();
            try {
                return insert.apply(code);
            } catch (DuplicateKeyException e) {
                if (attempt >= MAX_ATTEMPTS) {
                    throw e;
                }
                log.info("Invite code {} is already taken; trying another one", code);
            }
        }
    }

    /**
     * 사용자가 입력한 코드를 저장된 모양으로 맞춘다. 앞뒤 공백을 지우고 대문자로 바꾼다. 그래서 초대 코드는 대소문자를
     * 가리지 않는다("ab3cde"로도 "AB3CDE" 방에 들어간다).
     */
    static String normalize(String input) {
        return input.strip().toUpperCase(Locale.ROOT);
    }
}
