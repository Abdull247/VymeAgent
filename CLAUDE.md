# Repository AI Collaboration Rules

This file is read by AI coding assistants working on this repository. Its rules have priority over default general rules.

## General

- Reply in English. Keep answers short and direct.
- Use the file tools to read and write files instead of `cat` / `sed` / `echo >`.
- Android app: Kotlin + Compose + Hilt + Coroutines/Flow. Modules: `:app`, `:terminal-emulator`, `:terminal-view`. Application ID / namespace: `vyme.ai.agent` (debug suffix `.debug`, beta suffix `.beta`).
- **Use project components (hard rules)**:
  - **Text fields**: use `core/ui/AppTextField.kt` (with `appTextFieldColors()` / `dialogTextFieldColors()`) instead of raw `TextField` or local wrappers.
  - **Switches**: always use `core/ui/AppSwitch.kt`, not the native M3 `Switch`.
  - **Modal bottom sheets**: always use `core/ui/AdaptiveModalBottomSheet.kt`, not `ModalBottomSheet`. Add `.imePadding()` for long forms.
  - **Settings cards and rows**: reuse `SettingsGroup`, `SettingsRow`, `SettingsDivider`, `SettingsGroupHeader` from `feature/settings/presentation/component/SettingsGroupComponents.kt`.
  - **Swipe to delete**: always use `core/ui/SwipeToDeleteRow.kt`.
  - **Theme**: follow `core/theme/AIEditorTheme.kt` (`Spacing`, `Radius`, `MaterialTheme.semanticColors`). Do not hardcode random dimensions or colors.

## Build and verification

- After changing compiled code (`.kt` / `.gradle.kts` / `AndroidManifest.xml`), run a smoke compile before commit: `./gradlew :app:assembleUniversalDebug`.
- Before `git push`, run unit tests (`./gradlew :app:testUniversalDebugUnitTest`) and migration reconciliation (`python3 scripts/check_migrations.py`).
- Pure docs, resource text or `.md` changes can skip these checks.
- Never use aggregate tasks (`assembleDebug`, `test`, `build`) for daily checks: they run all three flavors and are very slow.
- Release artifacts: `app/build/outputs/apk/<flavor>/release/app-<flavor>-release.apk` and `.../bundle/<flavor>/release/app-<flavor>-release.aab`.
- Flavors split by ABI: `universal` (arm64-v8a + x86_64), `armsolo` (arm64-v8a only), `x86solo` (x86_64 only).
- Release signing reads `app/keystore.properties`. Never commit signing files. CI restores the keystore from GitHub secrets (`VYME_KEYSTORE_BASE64`, `VYME_KEYSTORE_PASSWORD`, `VYME_KEY_ALIAS`, `VYME_KEY_PASSWORD`).
- **`targetSdk` is locked at 28** (`minSdk = 26`): PRoot needs to execute binaries in the app's writable directory, which Android 10+ blocks. Do not raise it.

## Architecture map

Feature-based layered architecture + DDD. Entry point: `AIEditorApp` initializes `FileLogger`, `TerminalKeepaliveService` and `McpManager`.

- `core/`: shared infrastructure — `db/` (with `MigrationLoader.kt`), `net/`, `theme/`, `ui/`, `util/` (with `FileLogger`), `security/`, `watch/`, `xmlrender/`.
- `feature/` (`app/src/main/java/vyme/ai/agent/feature/`):
  - `agent`: core AI agent — prompts, tool registry and permissions, MCP, provider adapters (`data/remote/`: `anthropic` / `openai` / `gemini`).
  - `terminal`: terminal and sessions. Local mode uses Termux components + PRoot (`LinuxContainerEngine`); remote mode uses sshj.
  - `workspace`: workspaces and DocumentsProvider; remote uses `RemoteSftpFileAccess`.
  - `editor`: sora-editor editor. `git`: Git operations. `settings`: providers, logs, keep-alive and other settings.
  - `backup`: backup/restore and encryption. `credentials`: credential storage and injection. `browser`, `network`, `onboarding`, `memory`, `mcp` and others.
- Remote SSH path: `RemoteSshConnection` (shared sshj client) + `RemoteSshEngine` (commands) + `RemoteSftpFileAccess` (files) + `RemoteTerminalSessionManager` (terminal).
- Tool system: tools under `feature/agent/domain/tool/` register via `ToolRegistry`; execution permissions are governed by `ToolPermissionManager` and `ToolPermissionPolicyEngine`.
- MCP: `feature/agent/domain/mcp/` connects to remote servers and registers their tools dynamically. DI: Hilt, with per-feature DI modules.

### Database and migrations

Room (`feature/agent/data/local/database/AgentDatabase.kt` + DAOs). Migrations come in two forms; a version can use only one:

- **File-based (default)**: `core/db/MigrationLoader.kt` reads `app/src/main/assets/migrations/{VERSION}_description.sql`. `SqlScriptSplitter` splits statements (`;` inside strings is safe). Each migration runs in one transaction; failure rolls back and success is recorded in `migration_history`.
- **AutoMigration**: pure schema changes (add column/table/index) may use `@AutoMigration(from = N-1, to = N)`. Data cleanup, renames or constraint changes must use file-based migrations.

To change the schema:

1. Increase `SCHEMA_VERSION` in `AgentDatabase.kt` (currently 58).
2. File-based: add `app/src/main/assets/migrations/{VERSION}_description.sql`; numbers must be consecutive. AutoMigration: ensure `to == SCHEMA_VERSION` and `from` follows the highest file migration.
3. Run `python3 scripts/check_migrations.py` before push.

Hard rules for release lineages:

- **Published is frozen**: migrations in tags starting with `v*` cannot be changed or reused; fix with a new migration.
- **Renumber after merge**: when a hotfix branch with a migration marked by a tag merges back to `main`, unpublished migrations on `main` with numbers <= the published max must be renumbered after that max, then `SCHEMA_VERSION` must be raised.
- CI runs `scripts/check_migrations.py` before every build.

## Assets and strings

- `app/src/main/assets/prompts/` holds the AI prompt fragments. When an AI workflow changes (tools added/renamed/removed, parameter changes, agent behavior or prompt logic changes), update the matching files under `prompts/` (create if missing).
- User-visible UI text must live in `res/values/strings.xml` (English default). Use `stringResource(R.string.xxx)`; do not hardcode user-visible strings, including Chinese, in `.kt` files. Keep names semantic and lowercase with underscores; shared strings use the `common_` prefix.
- Built-in provider presets are maintained only in `data/providers.json` (fetched by the app on launch). Do not edit `app/src/main/assets/providers.json` (bundled fallback snapshot).

## Git commits

Conventional Commits (`.githooks/commit-msg` validates locally): `<type>(<scope>): <subject>`, body separated by a blank line.

- `type` ∈ `feat | fix | refactor | docs | style | chore | ci | build | perf | test`
- `scope` optional; use a module name: `agent | settings | terminal | workspace | git | ui | mcp | db | core | docs | build | deps`
- One-line subject in English, no trailing period. Example: `fix(settings): validate provider input on save`.
- Use `git commit --no-verify` only in emergencies.

## Branch workflow

Tag-driven releases; commits on `main` do not publish a release by themselves.

- New features, complex multi-file changes or refactors: use `feat/xxx` or `refactor/xxx`, then merge back to `main` after verification.
- Daily bug fixes, tests, CI/build changes, docs and resource text: commit directly to `main`.
- Preview hotfixes: branch `hotfix/xxx` from the RC tag.
- Delete merged branches after merging.

## Pull requests

Verify locally before pushing; do not merge remotely with `gh pr merge`.

1. Check state: `git fetch origin` → `gh pr view <N> --json state,mergeable,mergeStateStatus,headRefName,changedFiles` + `gh pr checks <N>` → `git rev-list --left-right --count origin/main...main`.
2. Fetch locally: `git fetch origin pull/<N>/head:pr-<N>` (do not use `gh pr checkout`).
3. Review the real diff with `gh pr diff <N>`. Check new dependencies, string keys in `strings.xml`, call signatures, security (network, credentials, command injection), and whether prompts/assets need updates. Run `python3 scripts/check_migrations.py` if migrations are included.
4. Conflict preview: `git merge-tree --write-tree --name-only main pr-<N>`.
5. Merge on a temporary branch: `git switch -c merge/pr-<N> main` → `git merge --no-ff pr-<N> -m "Merge pull request #<N>" -m "<title>"`.
6. If UI or interaction changed, build an APK and get real-device verification first.
7. Run tests, then `git switch main && git merge --ff-only merge/pr-<N> && git push origin main`.
8. Delete temporary branches.

**Stop and ask the user when**: local `main` has unpushed commits / conflict preview fails / the PR changes database migrations, build, CI or signing / review finds out-of-scope changes or quality issues / build or tests fail.

## Releases

Version numbers come from Git tags/commits, not hand edits. `versionName` comes from `gitVersionName()` (tag `v1.7.0` → `1.7.0`; commits after a tag → `1.7.0-dev.N+<hash>`); `versionCode` comes from `gitCommitCount()`.

### RC first or stable directly?

- **RC first**: new features or behavior changes (`x.Y.0`); build pipeline / signing / flavor / CI changes; container image / PRoot / ABI changes.
- **Stable directly**: docs, typos, resource text only (`x.y.Z`).
- Small pure bug fixes (`x.y.Z`) may go stable directly unless they touch startup or the container.

### Steps

0. **Update bundled model data (only before tagging)**: `python3 scripts/update-models-dev-assets.py` refreshes `app/src/main/assets/api.official.json` from models.dev (keeps the 12 built-in official providers, no new providers). Run only before tagging; never in daily commits. If the script fails, skip this step and do not retry or edit the snapshot by hand.
1. Tag the latest commit on `main` and push: `git tag v1.7.0-rc1 && git push origin v1.7.0-rc1`. Never tag a `feat/*` or `refactor/*` branch.
2. CI catches `v*` tags, derives the version, builds the APKs and publishes a GitHub Release.
3. Install the RC on a real device and test AI chat, terminal and container startup.
4. On problems: create `hotfix/xxx` from the RC tag, fix, bump rc and tag again, merge the fix back to `main`, push and delete the hotfix branch. Without problems: tag the stable `v1.7.0`.
   - If a hotfix has database migrations, they become frozen at the tag; renumber unpublished migrations on `main` after merging back and run `scripts/check_migrations.py` before push.
