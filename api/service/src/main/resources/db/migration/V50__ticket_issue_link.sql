-- An issue, in any tracker, that tickets are linked to. Kept once per URL, so details about the issue itself can be
-- added here later. An issue stays when its last link is removed.
CREATE TABLE issue
(
    id         bigserial PRIMARY KEY,
    url        text        NOT NULL UNIQUE,
    created_at timestamptz NOT NULL DEFAULT now()
);

-- Which tickets are linked to which issues. Many tickets can share one issue, for example duplicate requests during
-- an outage. Only when a ticket was linked is kept, never who linked it.
CREATE TABLE ticket_issue_link
(
    ticket_id  bigint      NOT NULL REFERENCES ticket (id) ON DELETE CASCADE,
    issue_id   bigint      NOT NULL REFERENCES issue (id),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (ticket_id, issue_id)
);

-- The Issues page groups tickets by issue.
CREATE INDEX ticket_issue_link_issue_id_idx ON ticket_issue_link (issue_id);
