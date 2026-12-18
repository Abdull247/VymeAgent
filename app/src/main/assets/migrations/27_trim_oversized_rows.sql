-- Clean up the data rows in agent_messages that exceed the limit due to the raw image/multimodal model returning oversized base64 images.
-- (SQLiteBlobTooBigException / CursorWindow single row limit of about 2MB causes crash at startup).
-- Lines with embedded data:image base64: truncated to the base64 starting point and appended
-- All remaining overlong fields are truncated to the safety threshold of 200,000 characters.
-- Note: Semicolons cannot appear in the SQL string literals of this file, otherwise they will be split and destroyed by MigrationLoader.

UPDATE agent_messages SET content = CASE
    WHEN instr(content, 'base64,') > 0 AND length(content) > 200000 THEN substr(content, 1, instr(content, 'base64,') - 1) || char(10) || '[Image data omitted: inline image payload too large]'
    WHEN length(content) > 200000 THEN substr(content, 1, 200000) || char(10) || '[Content too long, truncated]'
    ELSE content
END;

UPDATE agent_messages SET reasoning = CASE WHEN length(reasoning) > 200000 THEN substr(reasoning, 1, 200000) ELSE reasoning END;

UPDATE agent_messages SET toolArgs = CASE WHEN length(toolArgs) > 200000 THEN substr(toolArgs, 1, 200000) ELSE toolArgs END;

UPDATE agent_messages SET toolCallsJson = CASE WHEN length(toolCallsJson) > 200000 THEN substr(toolCallsJson, 1, 200000) ELSE toolCallsJson END;

UPDATE agent_messages SET attachmentsJson = CASE WHEN length(attachmentsJson) > 200000 THEN substr(attachmentsJson, 1, 200000) ELSE attachmentsJson END;
