-- There were two sets of schemas in v56: a8d5c5df. The newly installed library lacked the userAgent physical column. Previously (including the official version ≤52,
-- Migration 40 plus) libraries have this column. The version number of both types of libraries may be 56, which can no longer be distinguished by onOpen identity verification.
-- l 57 and rebuild ai_providers to unify the two types of libraries into the same column set. SQLite 3.18 None ADD COLUMN IF NOT EXISTS,
-- Adding a column fails with a duplicate column error on databases that already have it, so the table is always rebuilt (userAgent is backfilled as an empty string).
ALTER TABLE `ai_providers` RENAME TO `ai_providers_old`;

CREATE TABLE `ai_providers` (
    `id` TEXT NOT NULL,
    `name` TEXT NOT NULL,
    `type` TEXT NOT NULL,
    `apiKey` TEXT NOT NULL,
    `multiKeyEnabled` INTEGER NOT NULL,
    `apiKeys` TEXT NOT NULL,
    `keyRotationStrategy` TEXT NOT NULL,
    `keyFailoverThreshold` INTEGER NOT NULL,
    `keyCooldownMinutes` INTEGER NOT NULL,
    `keySwitchStatusCodes` TEXT NOT NULL,
    `baseUrl` TEXT NOT NULL,
    `defaultModel` TEXT NOT NULL,
    `models` TEXT NOT NULL,
    `selectedModel` TEXT NOT NULL,
    `isEnabled` INTEGER NOT NULL,
    `useFullUrl` INTEGER NOT NULL,
    `useResponseApi` INTEGER NOT NULL,
    `anthropicCacheBreakpoints` INTEGER NOT NULL,
    `openaiChatCacheKey` INTEGER NOT NULL,
    `balanceScriptPath` TEXT NOT NULL,
    `balanceRefreshInterval` INTEGER NOT NULL,
    `userAgent` TEXT NOT NULL,
    `customHeaders` TEXT NOT NULL,
    `sortOrder` INTEGER NOT NULL,
    `proxyEnabled` INTEGER NOT NULL,
    `proxyType` TEXT NOT NULL,
    `proxyHost` TEXT NOT NULL,
    `proxyPort` INTEGER NOT NULL,
    `proxyUsername` TEXT NOT NULL,
    `proxyPassword` TEXT NOT NULL,
    `scriptParams` TEXT NOT NULL,
    PRIMARY KEY(`id`)
);

INSERT INTO `ai_providers` (
    `id`, `name`, `type`, `apiKey`, `multiKeyEnabled`, `apiKeys`, `keyRotationStrategy`,
    `keyFailoverThreshold`, `keyCooldownMinutes`, `keySwitchStatusCodes`, `baseUrl`, `defaultModel`,
    `models`, `selectedModel`, `isEnabled`, `useFullUrl`, `useResponseApi`, `anthropicCacheBreakpoints`,
    `openaiChatCacheKey`, `balanceScriptPath`, `balanceRefreshInterval`, `userAgent`, `customHeaders`,
    `sortOrder`, `proxyEnabled`, `proxyType`, `proxyHost`, `proxyPort`, `proxyUsername`, `proxyPassword`,
    `scriptParams`
)
SELECT
    `id`, `name`, `type`, `apiKey`, `multiKeyEnabled`, `apiKeys`, `keyRotationStrategy`,
    `keyFailoverThreshold`, `keyCooldownMinutes`, `keySwitchStatusCodes`, `baseUrl`, `defaultModel`,
    `models`, `selectedModel`, `isEnabled`, `useFullUrl`, `useResponseApi`, `anthropicCacheBreakpoints`,
    `openaiChatCacheKey`, `balanceScriptPath`, `balanceRefreshInterval`, '', `customHeaders`,
    `sortOrder`, `proxyEnabled`, `proxyType`, `proxyHost`, `proxyPort`, `proxyUsername`, `proxyPassword`,
    `scriptParams`
FROM `ai_providers_old`;

DROP TABLE `ai_providers_old`;
