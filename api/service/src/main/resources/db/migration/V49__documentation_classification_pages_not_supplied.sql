-- Documentation gap analysis: tells the classification about pages that exist but were not sent,
-- which a context mode that chooses single pages lists in <pages_not_supplied>. A question that
-- clearly belongs to one of them is undetermined, not missing.
-- Version 1 is kept, so its prompt ID still names the text its results came from.
INSERT INTO analysis_prompt (type, version, content, is_in_use)
VALUES ('documentation_classification', 2, (
    SELECT replace(replace(content,
$old1$  is not divided into areas.
- <question>:$old1$,
$new1$  is not divided into areas.
- <pages_not_supplied>: the paths of pages that exist but are not in
  <documentation>, when the pages were chosen one by one. Otherwise it is empty.
- <question>:$new1$),
$old2$- the question clearly belongs to an area in <areas_not_supplied>, or to a part of
  the documentation that the supplied pages plainly point to and do not include, so
  the page that would answer it may exist but is not in front of you; or$old2$,
$new2$- the question clearly belongs to an area in <areas_not_supplied>, to a page in
  <pages_not_supplied>, or to a part of the documentation that the supplied pages
  plainly point to and do not include, so the page that would answer it may exist
  but is not in front of you; or$new2$)
    FROM analysis_prompt
    WHERE type = 'documentation_classification' AND version = 1
), FALSE);

-- Unflag the old prompt first to satisfy the one-in-use index.
UPDATE analysis_prompt SET is_in_use = FALSE WHERE type = 'documentation_classification' AND is_in_use;
UPDATE analysis_prompt SET is_in_use = TRUE WHERE type = 'documentation_classification' AND version = 2;
