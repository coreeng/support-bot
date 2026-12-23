-- Where a missing answer belongs, as the classification call gave it for a `missing` result: the
-- page it should be added to, and a heading for what should be written. With no gap_page the answer
-- needs a page that does not exist yet. Results that need work on the same page are shown as one
-- gap, so nothing but these columns says which gap a ticket is in.
ALTER TABLE doc_analysis
    ADD COLUMN gap_page  TEXT,
    ADD COLUMN gap_title TEXT,
    ADD CONSTRAINT doc_analysis_gap_check
        CHECK (classification IS NOT DISTINCT FROM 'missing' OR (gap_page IS NULL AND gap_title IS NULL));
