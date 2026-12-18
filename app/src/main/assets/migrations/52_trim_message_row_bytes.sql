-- Clean up the lines in agent_messages where the total amount of text exceeds the limit.
-- When the sum of all large text fields in a single row exceeds the SQLite CursorWindow (approximately 2MB) security budget, the row may not be
-- Load the window and throw IllegalStateException Couldnt read row N, col 0 from CursorWindow when reading the message.
-- and opening the chat crashes. Writes now limit each field by UTF-8 bytes, this pass cleans up existing rows.
-- The character upper limit is taken as one-third of the byte budget (a single Chinese character is up to 3 bytes) to ensure that the actual number of bytes after reduction falls within the budget.
UPDATE agent_messages SET
    content = substr(content, 1, 50000),
    toolCallsJson = CASE WHEN toolCallsJson IS NULL THEN NULL ELSE substr(toolCallsJson, 1, 33333) END,
    toolArgs = CASE WHEN toolArgs IS NULL THEN NULL ELSE substr(toolArgs, 1, 666) END,
    reasoning = CASE WHEN reasoning IS NULL THEN NULL ELSE substr(reasoning, 1, 33333) END,
    signature = CASE WHEN signature IS NULL THEN NULL ELSE substr(signature, 1, 33333) END,
    attachmentsJson = CASE WHEN attachmentsJson IS NULL THEN NULL ELSE substr(attachmentsJson, 1, 6666) END,
    thinkingBlocksJson = CASE WHEN thinkingBlocksJson IS NULL THEN NULL ELSE substr(thinkingBlocksJson, 1, 33333) END
WHERE (length(CAST(content AS BLOB))
    + coalesce(length(CAST(toolCallsJson AS BLOB)), 0)
    + coalesce(length(CAST(toolArgs AS BLOB)), 0)
    + coalesce(length(CAST(reasoning AS BLOB)), 0)
    + coalesce(length(CAST(signature AS BLOB)), 0)
    + coalesce(length(CAST(attachmentsJson AS BLOB)), 0)
    + coalesce(length(CAST(thinkingBlocksJson AS BLOB)), 0)) > 600000;
