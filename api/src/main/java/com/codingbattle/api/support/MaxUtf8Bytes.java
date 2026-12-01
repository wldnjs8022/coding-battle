package com.codingbattle.api.support;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 문자열을 UTF-8로 바꾼 바이트 수가 value 이하인지 검사한다. null은 통과시킨다(@NotNull, @NotBlank가 따로 본다).
 *
 * <p>{@code @Size}는 글자 수(정확히는 UTF-16 단위 수)를 센다. 한글은 UTF-8로 한 글자에 3바이트라서,
 * 저장하는 크기를 제한하려면 바이트로 세야 한다.
 */
@Documented
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = MaxUtf8BytesValidator.class)
public @interface MaxUtf8Bytes {

    /** 허용하는 최대 바이트 수. */
    int value();

    String message() default "허용된 크기를 넘었어요.";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
