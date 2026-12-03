-- When the escalated team first responded. Kept on the escalation row rather than as an escalation_log
-- event, because the escalation's opened and resolved times are read from its first and last log rows.
ALTER TABLE escalation ADD COLUMN acknowledged_at timestamptz;

-- Escalations that already exist are not tracked: their first response may have come before capture started, so a
-- later one would be recorded in its place. Existing rows get false and new rows true.
ALTER TABLE escalation ADD COLUMN ack_tracked boolean NOT NULL DEFAULT false;
ALTER TABLE escalation ALTER COLUMN ack_tracked SET DEFAULT true;

-- Every thread reply and reaction looks for escalations it could acknowledge; these cover only those rows.
CREATE INDEX escalation_ackable_thread_idx
    ON escalation (channel_id, thread_ts)
    WHERE status = 'opened' AND source = 'manual' AND ack_tracked AND acknowledged_at IS NULL;

CREATE INDEX escalation_ackable_notice_idx
    ON escalation (channel_id, created_message_ts)
    WHERE status = 'opened' AND source = 'manual' AND ack_tracked AND acknowledged_at IS NULL;

-- Same body as V5; source, ack_ts and ack_tracked are appended, which CREATE OR REPLACE VIEW allows.
CREATE OR REPLACE VIEW aggregated_escalation_data AS
SELECT e.id AS escalation_id,
       e.ticket_id AS ticket_id,
       e.team AS team_id,
       e.status AS status,
       ( SELECT min(l.date) AS min
            FROM escalation_log l
            WHERE l.escalation_id = e.id AND l.event = 'opened') AS open_ts,
    ( SELECT max(l.date) AS max
            FROM escalation_log l
            WHERE l.escalation_id = e.id AND l.event = 'resolved') AS resolved_ts,
    ( SELECT array_agg(tag.code) AS array_agg
            FROM escalation_to_tag ett
            JOIN tag ON tag.code = ett.tag_code
            WHERE ett.escalation_id = e.id) AS tag_ids,
    ( SELECT array_agg(tag.label) AS array_agg
            FROM escalation_to_tag ett
            JOIN tag ON tag.code = ett.tag_code
            WHERE ett.escalation_id = e.id) AS tags,
    e.source AS source,
    e.acknowledged_at AS ack_ts,
    e.ack_tracked AS ack_tracked
FROM escalation e;
