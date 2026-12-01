package com.codingbattle.common.problem;

import java.nio.file.Path;

/**
 * tests/ 폴더의 입력·출력 파일 한 쌍.
 *
 * @param name   파일 이름의 번호 부분 (예: "01")
 * @param input  tests/01.in
 * @param output tests/01.out
 */
public record TestCase(String name, Path input, Path output) {
}
