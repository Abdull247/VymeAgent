-- Create indexes for message table sessionId and session table workspacePath to eliminate full table scans during cold start and message query.
CREATE INDEX IF NOT EXISTS index_agent_messages_sessionId ON agent_messages(sessionId);
CREATE INDEX IF NOT EXISTS index_chat_sessions_workspacePath ON chat_sessions(workspacePath);
