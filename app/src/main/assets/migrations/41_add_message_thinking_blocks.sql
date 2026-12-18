-- Anthropic thinking / redacted_thinking content block, as-is snapshot (JSON text) of Gemini model wheel parts.
-- These blocks must not be modified when transmitted back and must maintain their original order. The signature single field cannot carry redacted opaque data and part-level signatures.
ALTER TABLE agent_messages ADD COLUMN thinkingBlocksJson TEXT DEFAULT NULL
