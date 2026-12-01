package com.codingbattle.common.problem;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * problems/ 폴더를 읽어 {@link ProblemDefinition}으로 만든다.
 *
 * <pre>
 * problems/{slug}/
 *   problem.md      맨 위 '---' 사이에 title, timeLimitMs, memoryMb. 그 아래는 문제 본문(마크다운)
 *   hints.md        "## " 제목마다 힌트 하나 (없어도 된다)
 *   tests/01.in     입력
 *   tests/01.out    기대 출력
 * </pre>
 *
 * 이름이 '.'이나 '_'로 시작하는 폴더(예: _template)는 건너뛴다. 형식이 틀리면
 * {@link ProblemFormatException}을 던져서 잘못된 문제가 조용히 들어가지 않게 한다.
 */
public final class ProblemLoader {

    public static final int DEFAULT_TIME_LIMIT_MS = 2000;
    public static final int DEFAULT_MEMORY_MB = 256;

    private static final Pattern SLUG = Pattern.compile("[a-z0-9]+(?:-[a-z0-9]+)*");
    private static final Pattern TEST_FILE = Pattern.compile("(\\d{2,3})\\.(in|out)");
    private static final Set<String> FRONT_MATTER_KEYS = Set.of("title", "timeLimitMs", "memoryMb");
    // api가 문제를 저장하는 problems 테이블의 열 크기(slug VARCHAR(64), title VARCHAR(100))와 맞춘다.
    private static final int MAX_SLUG_LENGTH = 64;
    private static final int MAX_TITLE_LENGTH = 100;

    /** problemsDir 아래의 문제를 폴더 이름순으로 모두 읽는다. */
    public List<ProblemDefinition> loadAll(Path problemsDir) {
        if (!Files.isDirectory(problemsDir)) {
            throw new ProblemFormatException("problems folder not found: " + problemsDir.toAbsolutePath());
        }
        List<Path> problemDirs;
        try (Stream<Path> children = Files.list(problemsDir)) {
            problemDirs = children
                    .filter(Files::isDirectory)
                    .filter(dir -> !isIgnored(dir.getFileName().toString()))
                    .sorted(Comparator.comparing(dir -> dir.getFileName().toString()))
                    .toList();
        } catch (IOException e) {
            throw new ProblemFormatException("cannot list " + problemsDir.toAbsolutePath(), e);
        }
        List<ProblemDefinition> problems = new ArrayList<>();
        for (Path dir : problemDirs) {
            problems.add(load(dir));
        }
        return List.copyOf(problems);
    }

    /** 문제 폴더 하나를 읽는다. */
    public ProblemDefinition load(Path problemDir) {
        String slug = problemDir.getFileName().toString();
        if (!SLUG.matcher(slug).matches()) {
            throw error(slug, "folder name must use lowercase letters, digits and single hyphens");
        }
        if (slug.length() > MAX_SLUG_LENGTH) {
            throw error(slug, "folder name is longer than " + MAX_SLUG_LENGTH + " characters");
        }
        Path problemMd = problemDir.resolve("problem.md");
        if (!Files.isRegularFile(problemMd)) {
            throw error(slug, "problem.md is missing");
        }
        Statement statement = parseProblemMd(slug, readText(slug, problemMd));

        Path hintsMd = problemDir.resolve("hints.md");
        List<String> hints = Files.isRegularFile(hintsMd) ? parseHints(readText(slug, hintsMd)) : List.of();

        List<TestCase> testCases = loadTestCases(slug, problemDir.resolve("tests"));
        return new ProblemDefinition(
                slug,
                statement.title(),
                statement.body(),
                statement.timeLimitMs(),
                statement.memoryMb(),
                hints,
                testCases,
                hashOf(slug, testCases));
    }

    private static boolean isIgnored(String folderName) {
        return folderName.startsWith(".") || folderName.startsWith("_");
    }

    private record Statement(String title, int timeLimitMs, int memoryMb, String body) {
    }

    private static Statement parseProblemMd(String slug, String text) {
        List<String> lines = text.lines().toList();
        if (lines.isEmpty() || !lines.get(0).strip().equals("---")) {
            throw error(slug, "problem.md must start with a '---' front matter block");
        }
        int end = -1;
        for (int i = 1; i < lines.size(); i++) {
            if (lines.get(i).strip().equals("---")) {
                end = i;
                break;
            }
        }
        if (end < 0) {
            throw error(slug, "front matter in problem.md is not closed with '---'");
        }

        Map<String, String> values = new HashMap<>();
        for (int i = 1; i < end; i++) {
            String line = lines.get(i).strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int colon = line.indexOf(':');
            if (colon <= 0) {
                throw error(slug, "problem.md line " + (i + 1) + " is not 'key: value'");
            }
            String key = line.substring(0, colon).strip();
            if (!FRONT_MATTER_KEYS.contains(key)) {
                throw error(slug, "unknown front matter key '" + key + "' (allowed: " + FRONT_MATTER_KEYS + ")");
            }
            if (values.put(key, unquote(line.substring(colon + 1).strip())) != null) {
                throw error(slug, "front matter key '" + key + "' appears twice");
            }
        }

        String title = values.get("title");
        if (title == null || title.isBlank()) {
            throw error(slug, "front matter needs a title");
        }
        if (title.length() > MAX_TITLE_LENGTH) {
            throw error(slug, "title is longer than " + MAX_TITLE_LENGTH + " characters");
        }
        int timeLimitMs = intValue(slug, values, "timeLimitMs", DEFAULT_TIME_LIMIT_MS, 100, 10_000);
        int memoryMb = intValue(slug, values, "memoryMb", DEFAULT_MEMORY_MB, 32, 1024);

        String body = String.join("\n", lines.subList(end + 1, lines.size())).strip();
        if (body.isEmpty()) {
            throw error(slug, "problem.md has no statement below the front matter");
        }
        return new Statement(title, timeLimitMs, memoryMb, body);
    }

    private static String unquote(String value) {
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' || first == '\'') && first == last) {
                return value.substring(1, value.length() - 1);
            }
        }
        return value;
    }

    private static int intValue(String slug, Map<String, String> values, String key, int defaultValue, int min, int max) {
        String raw = values.get(key);
        if (raw == null) {
            return defaultValue;
        }
        int value;
        try {
            value = Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            throw error(slug, key + " must be a whole number, got '" + raw + "'");
        }
        if (value < min || value > max) {
            throw error(slug, key + " must be between " + min + " and " + max + ", got " + value);
        }
        return value;
    }

    /** "## " 제목 하나가 힌트 하나다. 첫 제목 앞의 글은 무시한다. */
    static List<String> parseHints(String text) {
        List<String> hints = new ArrayList<>();
        StringBuilder current = null;
        for (String line : text.lines().toList()) {
            if (line.startsWith("## ")) {
                addHint(hints, current);
                current = new StringBuilder();
            } else if (current != null) {
                current.append(line).append('\n');
            }
        }
        addHint(hints, current);
        return List.copyOf(hints);
    }

    private static void addHint(List<String> hints, StringBuilder section) {
        if (section == null) {
            return;
        }
        String hint = section.toString().strip();
        if (!hint.isEmpty()) {
            hints.add(hint);
        }
    }

    private static List<TestCase> loadTestCases(String slug, Path testsDir) {
        if (!Files.isDirectory(testsDir)) {
            throw error(slug, "tests/ folder is missing");
        }
        Map<String, Path> inputs = new TreeMap<>();
        Map<String, Path> outputs = new TreeMap<>();
        try (Stream<Path> files = Files.list(testsDir)) {
            for (Path file : files.toList()) {
                String fileName = file.getFileName().toString();
                if (fileName.startsWith(".")) {
                    continue;
                }
                Matcher matcher = TEST_FILE.matcher(fileName);
                if (!matcher.matches() || !Files.isRegularFile(file)) {
                    throw error(slug, "unexpected entry in tests/: " + fileName + " (expected names like 01.in, 01.out)");
                }
                Map<String, Path> target = matcher.group(2).equals("in") ? inputs : outputs;
                target.put(matcher.group(1), file);
            }
        } catch (IOException e) {
            throw new ProblemFormatException("[" + slug + "] cannot list tests/", e);
        }

        if (inputs.isEmpty()) {
            throw error(slug, "tests/ has no .in files");
        }
        for (String name : inputs.keySet()) {
            if (!outputs.containsKey(name)) {
                throw error(slug, "tests/" + name + ".in has no matching .out");
            }
        }
        for (String name : outputs.keySet()) {
            if (!inputs.containsKey(name)) {
                throw error(slug, "tests/" + name + ".out has no matching .in");
            }
        }

        // "01"과 "001"처럼 번호가 같은 이름이 둘이면 순서가 모호하다.
        Map<Integer, String> byNumber = new HashMap<>();
        for (String name : inputs.keySet()) {
            String previous = byNumber.put(Integer.parseInt(name), name);
            if (previous != null) {
                throw error(slug, "tests/" + previous + " and tests/" + name + " have the same number");
            }
        }

        return inputs.keySet().stream()
                .sorted(Comparator.comparingInt(Integer::parseInt))
                .map(name -> new TestCase(name, inputs.get(name), outputs.get(name)))
                .toList();
    }

    /**
     * 테스트케이스를 번호순으로 이어 붙여 SHA-256을 낸다. 이름, 입력, 출력 사이에는 0 바이트를 넣어
     * "1"+"23"과 "12"+"3"처럼 경계만 다른 경우를 구분한다.
     */
    private static String hashOf(String slug, List<TestCase> testCases) {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
        for (TestCase testCase : testCases) {
            digest.update(testCase.name().getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(readBytes(slug, testCase.input()));
            digest.update((byte) 0);
            digest.update(readBytes(slug, testCase.output()));
            digest.update((byte) 0);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String readText(String slug, Path file) {
        String text = new String(readBytes(slug, file), StandardCharsets.UTF_8);
        return text.startsWith("﻿") ? text.substring(1) : text;
    }

    private static byte[] readBytes(String slug, Path file) {
        try {
            return Files.readAllBytes(file);
        } catch (IOException e) {
            throw new ProblemFormatException("[" + slug + "] cannot read " + file.getFileName(), e);
        }
    }

    private static ProblemFormatException error(String slug, String message) {
        return new ProblemFormatException("[" + slug + "] " + message);
    }
}
