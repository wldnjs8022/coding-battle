package com.codingbattle.common.problem;

/**
 * problems/ 폴더의 파일이 약속한 형식과 다를 때 던진다.
 */
public class ProblemFormatException extends RuntimeException {

    public ProblemFormatException(String message) {
        super(message);
    }

    public ProblemFormatException(String message, Throwable cause) {
        super(message, cause);
    }
}
