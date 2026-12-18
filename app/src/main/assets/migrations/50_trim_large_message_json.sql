-- Clean up the overly large JSON snapshot fields in agent_messages to prevent a single row from exceeding the SQLite CursorWindows approximately 2MB limit
-- As a result, SQLiteBlobTooBigException is thrown when reading messages, and the chat page crashes.
-- toolCallsJson / thinkingBlocksJson / attachmentsJson previously did not have a length limit when it was dropped into the library.
-- Very large tool input parameters (such as writeFile to write large files) or long-thinking snapshots will overflow the data rows. JSON is not parsable after truncation,
-- Readers are downgraded to empty lists/empty snapshots via runCatching without crashing.
UPDATE agent_messages SET toolCallsJson = CASE WHEN length(toolCallsJson) > 200000 THEN substr(toolCallsJson, 1, 200000) ELSE toolCallsJson END;
UPDATE agent_messages SET thinkingBlocksJson = CASE WHEN length(thinkingBlocksJson) > 200000 THEN substr(thinkingBlocksJson, 1, 200000) ELSE thinkingBlocksJson END;
UPDATE agent_messages SET attachmentsJson = CASE WHEN length(attachmentsJson) > 200000 THEN substr(attachmentsJson, 1, 200000) ELSE attachmentsJson END;
