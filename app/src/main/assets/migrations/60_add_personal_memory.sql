-- Personal memory store: one row per stable fact about the user plus one row of onboarding progress.
-- Generic category/key identity keeps future memory categories schema-free.
CREATE TABLE IF NOT EXISTS `personal_memories` (
  `id` TEXT NOT NULL,
  `category` TEXT NOT NULL,
  `key` TEXT NOT NULL,
  `value` TEXT NOT NULL,
  `source` TEXT NOT NULL,
  `confidence` REAL NOT NULL,
  `sessionId` TEXT,
  `createdAt` INTEGER NOT NULL,
  `updatedAt` INTEGER NOT NULL,
  PRIMARY KEY(`id`)
);

CREATE UNIQUE INDEX IF NOT EXISTS `index_personal_memories_category_key` ON `personal_memories` (`category`, `key`);
CREATE INDEX IF NOT EXISTS `index_personal_memories_updatedAt` ON `personal_memories` (`updatedAt`);

CREATE TABLE IF NOT EXISTS `personal_profile` (
  `id` INTEGER NOT NULL,
  `onboardingStep` TEXT,
  `onboardingCompleted` INTEGER NOT NULL,
  `completedAt` INTEGER,
  `updatedAt` INTEGER NOT NULL,
  PRIMARY KEY(`id`)
);
