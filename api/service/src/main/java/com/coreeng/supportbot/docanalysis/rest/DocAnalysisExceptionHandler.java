package com.coreeng.supportbot.docanalysis.rest;

import com.coreeng.supportbot.analysis.AnalysisPromptConflictException;
import com.coreeng.supportbot.analysis.AnalysisPromptLoadException;
import com.coreeng.supportbot.docanalysis.InvalidDocAnalysisPromptException;
import com.coreeng.supportbot.docanalysis.UnknownDocAnalysisPromptException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = {DocAnalysisController.class, DocAnalysisPromptController.class})
@Slf4j
public class DocAnalysisExceptionHandler {

    @ExceptionHandler(InvalidDocAnalysisWindowException.class)
    public ProblemDetail handleInvalidWindow(InvalidDocAnalysisWindowException failure) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, failure.getMessage());
        problem.setTitle("Invalid documentation analysis window");
        problem.setProperty("code", "DOCUMENTATION_ANALYSIS_WINDOW_INVALID");
        return problem;
    }

    @ExceptionHandler(InvalidDocAnalysisPromptException.class)
    public ProblemDetail handleInvalidPrompt(InvalidDocAnalysisPromptException failure) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, failure.getMessage());
        problem.setTitle("Invalid documentation analysis prompt");
        problem.setProperty("code", "DOCUMENTATION_ANALYSIS_PROMPT_INVALID");
        return problem;
    }

    @ExceptionHandler(UnknownDocAnalysisPromptException.class)
    public ProblemDetail handleUnknownPrompt(UnknownDocAnalysisPromptException failure) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.NOT_FOUND, "The documentation analysis sends no such prompt.");
        problem.setTitle("Unknown documentation analysis prompt");
        problem.setProperty("code", "DOCUMENTATION_ANALYSIS_PROMPT_UNKNOWN");
        return problem;
    }

    /** Someone else saved the prompt first: the page reloads it rather than overwrite their text unseen. */
    @ExceptionHandler(AnalysisPromptConflictException.class)
    public ProblemDetail handlePromptConflict(AnalysisPromptConflictException failure) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT, "The prompt has been changed since it was loaded.");
        problem.setTitle("Documentation analysis prompt changed");
        problem.setProperty("code", "DOCUMENTATION_ANALYSIS_PROMPT_CONFLICT");
        return problem;
    }

    @ExceptionHandler(AnalysisPromptLoadException.class)
    public ProblemDetail handlePromptLoadFailure(AnalysisPromptLoadException failure) {
        log.atError().setCause(failure).log("Failed to load the documentation analysis prompts");
        ProblemDetail problem =
                ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "Analysis prompt is unavailable.");
        problem.setTitle("Analysis prompt unavailable");
        problem.setProperty("code", "ANALYSIS_PROMPT_LOAD_FAILED");
        return problem;
    }
}
