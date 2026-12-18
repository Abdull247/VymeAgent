-- Record the mode before entering PLAN mode (such as AUTO) for recovery when exiting PLAN:
-- Any previous exit from PLAN always returns to BUILD, causing the automatic mode to be overwritten after the user enters PLAN from AUTO.
ALTER TABLE chat_sessions ADD COLUMN modeBeforePlan TEXT DEFAULT NULL;