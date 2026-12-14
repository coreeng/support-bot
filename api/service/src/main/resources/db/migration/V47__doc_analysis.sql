-- Documentation gap analysis: one row per ticket, holding either its result or its last failed
-- attempt. prompt_id is the whole identity of the analysis a row was made under: a fingerprint of the
-- classification prompt, target-input-tokens and the documentation source's own fingerprint (its type,
-- prompts and settings). A row counts only while its prompt_id is the one in use, so a change to any
-- of those makes it stale with no further check. The next attempt replaces the row.
CREATE TABLE doc_analysis
(
    ticket_id      BIGINT PRIMARY KEY REFERENCES ticket (id) ON DELETE CASCADE,
    prompt_id      TEXT      NOT NULL,
    classification TEXT,
    source         TEXT,
    docs_version   TEXT,
    question       TEXT,
    answer_summary TEXT,
    tags           VARCHAR[] NOT NULL DEFAULT '{}',
    product_areas  VARCHAR[] NOT NULL DEFAULT '{}',
    doc_paths      VARCHAR[] NOT NULL DEFAULT '{}',
    evidence_quote TEXT,
    rationale      TEXT,
    model          TEXT,
    analysed_at    TIMESTAMPTZ,
    failed_at      TIMESTAMPTZ,
    failure_reason TEXT,
    attempts       INTEGER   NOT NULL DEFAULT 0,
    retryable      BOOLEAN,

    CONSTRAINT doc_analysis_classification_check
        CHECK (classification IN ('correct', 'missing', 'incorrect', 'not_applicable')),
    CONSTRAINT doc_analysis_attempts_check
        CHECK (attempts >= 0),
    CONSTRAINT doc_analysis_result_or_failure_check
        CHECK ((classification IS NOT NULL AND source IS NOT NULL AND docs_version IS NOT NULL
                AND question IS NOT NULL AND rationale IS NOT NULL AND model IS NOT NULL
                AND analysed_at IS NOT NULL
                AND failed_at IS NULL AND failure_reason IS NULL AND retryable IS NULL)
            OR (classification IS NULL AND source IS NULL AND docs_version IS NULL AND question IS NULL
                AND answer_summary IS NULL AND evidence_quote IS NULL AND rationale IS NULL
                AND model IS NULL AND analysed_at IS NULL
                AND tags = '{}' AND product_areas = '{}' AND doc_paths = '{}'
                AND failed_at IS NOT NULL AND failure_reason IS NOT NULL AND retryable IS NOT NULL
                AND attempts >= 1))
);
