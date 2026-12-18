-- Add a retry count field to the LLM call record table to record the number of underlying retries that occurred in a single interaction
ALTER TABLE llm_call_records ADD COLUMN retryCount INTEGER NOT NULL DEFAULT 0;
