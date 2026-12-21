package com.coreeng.supportbot.docanalysis.rest;

import com.coreeng.supportbot.analysis.AnalysisPromptConflictException;
import com.coreeng.supportbot.analysis.AnalysisPromptLoadException;
import com.coreeng.supportbot.docanalysis.DocAnalysisPromptSaveLimitException;
import com.coreeng.supportbot.docanalysis.InvalidDocAnalysisPromptException;
import com.coreeng.supportbot.docanalysis.UnknownDocAnalysisPromptException;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = {DocAnalysisController.class, DocAnalysisPromptController.class})
@Slf4j
public class DocAnalysisExceptionHandler {

    private static final DateTimeFormatter SAVE_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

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

    /** The detail is shown to the user as it is, so it says when the next save is possible. */
    @ExceptionHandler(DocAnalysisPromptSaveLimitException.class)
    public ProblemDetail handlePromptSaveLimit(DocAnalysisPromptSaveLimitException failure) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.TOO_MANY_REQUESTS,
                "This prompt has been saved " + failure.maxSavesPerDay()
                        + " times in the last 24 hours, the most allowed. It can be saved again after "
                        // Rounded up: a save tried at the minute named must not be refused again.
                        + SAVE_TIME.format(failure.nextSaveAt().plusSeconds(59).truncatedTo(ChronoUnit.MINUTES))
                        + ".");
        problem.setTitle("Documentation analysis prompt saved too often");
        problem.setProperty("code", "DOCUMENTATION_ANALYSIS_PROMPT_SAVE_LIMIT");
        problem.setProperty("nextSaveAt", failure.nextSaveAt().toString());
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
