-- Where a missing answer belongs, as the classification call gave it for a `missing` result: the
-- page it should be added to, and a heading for what should be written. With no gap_page the answer
-- needs a page that does not exist yet. Results that need work on the same page are shown as one
-- gap, so nothing but these columns says which gap a ticket is in.
--
-- No constraint ties them to `missing`: an earlier release leaves them as they are when it saves a
-- row again, so a constraint would refuse its save and stop its runs after a rollback.
ALTER TABLE doc_analysis
    ADD COLUMN gap_page  TEXT,
    ADD COLUMN gap_title TEXT;
