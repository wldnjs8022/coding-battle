package com.codingbattle.api.problem;

import com.codingbattle.api.support.ApiException;
import com.codingbattle.api.support.ErrorCode;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/problems")
public class ProblemController {

    private final ProblemRepository problemRepository;

    public ProblemController(ProblemRepository problemRepository) {
        this.problemRepository = problemRepository;
    }

    @GetMapping
    public List<ProblemSummaryResponse> list() {
        return problemRepository.findAllByOrderBySlugAsc().stream()
                .map(ProblemSummaryResponse::from)
                .toList();
    }

    @GetMapping("/{slug}")
    public ProblemDetailResponse detail(@PathVariable String slug) {
        return problemRepository.findBySlug(slug)
                .map(ProblemDetailResponse::from)
                .orElseThrow(() -> new ApiException(ErrorCode.PROBLEM_NOT_FOUND));
    }
}
