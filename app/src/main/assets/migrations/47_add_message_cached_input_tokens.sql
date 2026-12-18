-- The number of input tokens that hit the server cache during this call of the assistant message drop is displayed below the bubble to display the cache hit rate of each message.
ALTER TABLE agent_messages ADD COLUMN cachedInputTokens INTEGER NOT NULL DEFAULT 0;
