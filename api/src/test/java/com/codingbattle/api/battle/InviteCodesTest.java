package com.codingbattle.api.battle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

/** 초대 코드의 모양, 겹쳤을 때 다시 넣기, 사용자가 입력한 코드 맞추기. */
class InviteCodesTest {

    @Test
    void codesAreSixCharactersWithoutLookAlikes() {
        InviteCodes codes = new InviteCodes();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 2_000; i++) {
            String code = codes.next();
            assertThat(code).hasSize(6).matches("[A-HJ-NP-Z2-9]{6}");
            seen.add(code);
        }
        // 32^6가지에서 2,000개를 뽑으면 거의 겹치지 않는다. 늘 같은 코드가 나오는 실수를 잡는다.
        assertThat(seen).hasSizeGreaterThan(1_990);
    }

    @Test
    void theAlphabetHasNoZeroOhOneOrEye() {
        assertThat(InviteCodes.ALPHABET).hasSize(32).doesNotContain("0", "O", "1", "I");
    }

    @Test
    void aTakenCodeIsReplacedWithANewOne() {
        // 같은 씨앗의 난수로 미리 뽑아 둔 첫 코드를 "이미 있는 코드"로 만든다.
        String taken = new InviteCodes(new Random(42)).next();
        List<String> tried = new ArrayList<>();

        String inserted = new InviteCodes(new Random(42)).insertUnique(code -> {
            tried.add(code);
            if (code.equals(taken)) {
                throw new DuplicateKeyException("Duplicate entry '" + code + "' for key 'uk_battles_invite_code'");
            }
            return code;
        });

        assertThat(tried).hasSize(2).first().isEqualTo(taken);
        assertThat(inserted).isEqualTo(tried.get(1)).isNotEqualTo(taken);
    }

    @Test
    void itGivesUpAfterFiveCollisionsInARow() {
        List<String> tried = new ArrayList<>();

        assertThatThrownBy(() -> new InviteCodes().insertUnique(code -> {
            tried.add(code);
            throw new DuplicateKeyException("always taken");
        })).isInstanceOf(DuplicateKeyException.class);
        assertThat(tried).hasSize(InviteCodes.MAX_ATTEMPTS);
    }

    @Test
    void typedCodesAreTrimmedAndUpperCased() {
        assertThat(InviteCodes.normalize("  ab3cde \n")).isEqualTo("AB3CDE");
    }
}
