-- V20: recurring invitations (a tutor every Mon/Wed/Fri 4-6 pm, a physiotherapist every morning for a month).
--
-- A recurring invitation is a multiple-entry pass (V19) with a weekly schedule: the days in recurrence_days
-- (ordered codes, e.g. 'MON,WED,FRI') between daily_start and daily_end, in the society's time zone, while the pass
-- is valid (valid_from .. valid_until, at most 90 days). The gate lets the visitor in only inside a scheduled slot;
-- every entry is its own visit, as for any multiple-entry pass. Revoking (cancel) stops all future days.
-- Windows crossing midnight are not supported (daily_end must be after daily_start).

ALTER TABLE visitors
    ADD COLUMN recurrence_days varchar(27),
    ADD COLUMN daily_start     time,
    ADD COLUMN daily_end       time;

ALTER TABLE visitors ADD CONSTRAINT ck_visitors_recurrence CHECK (
    (recurrence_days IS NULL AND daily_start IS NULL AND daily_end IS NULL)
    OR (recurrence_days ~ '^(MON|TUE|WED|THU|FRI|SAT|SUN)(,(MON|TUE|WED|THU|FRI|SAT|SUN)){0,6}$'
        AND daily_start IS NOT NULL AND daily_end IS NOT NULL AND daily_end > daily_start
        AND entry_mode = 'MULTIPLE' AND source = 'INVITATION' AND pass_id IS NULL));
