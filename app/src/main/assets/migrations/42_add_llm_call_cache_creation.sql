-- The number of tokens written to the server cache (Anthropic cache_creation_input_tokens) is included in the cost estimate based on the individual unit price.
ALTER TABLE llm_call_records ADD COLUMN cacheCreationTokens INTEGER NOT NULL DEFAULT 0
