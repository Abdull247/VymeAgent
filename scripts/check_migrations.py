#!/usr/bin/env python3
"""Migration version number reconciliation script。

exist CI Build and merge locally with database migration PR/Run when branching，Check three types of invariants：

1. continuity：assets/migrations The version number in is strictly increasing、continuous、No duplication
   （Prevent missing files from appearing after adding deleting and migrating files，As a result a certain user was upgraded fallback Clear warehouse）；
2. consistency：AgentDatabase.kt of SCHEMA_VERSION Must be equal to the maximum migration version；
3. Freeze issued：The version number is less than or equal to any v* tag superior SCHEMA_VERSION migration file，
   The content must match the tag Its word for word——Already hit tag Published migrations cannot be modified、Not reusable。
   Explanation in case of violation main Not here hotfix Move unreleased migrations back when merging，or someone has tampered with a published migration。

Depend on local git refs：CI use actions/checkout fetch-depth: 0（Contains tags）Thats it，Local please first git fetch --tags。
usage：python3 scripts/check_migrations.py   （exit code 0 = pass，1 = There is conflict）
"""

import os
import re
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MIGRATIONS_REL = "app/src/main/assets/migrations"
DB_REL = "app/src/main/java/vyme/ai/agent/feature/agent/data/local/database/AgentDatabase.kt"
MIGRATIONS_DIR = os.path.join(ROOT, MIGRATIONS_REL)
DB_FILE = os.path.join(ROOT, DB_REL)

errors = []
notes = []


def git(args):
    """Return (returncode, stdout_text), stdout is uniformly decoded according to UTF-8 to avoid locale influence."""
    proc = subprocess.run(["git", "-C", ROOT] + args, capture_output=True)
    return proc.returncode, proc.stdout.decode("utf-8", errors="replace")


def norm(text):
    return text.replace("\r\n", "\n").rstrip("\n")


# ---------- 1. Read the local migration file ----------
versions = {}  # version -> file name
for name in sorted(os.listdir(MIGRATIONS_DIR)):
    m = re.match(r"(\d+)_", name)
    if not m or not name.endswith(".sql"):
        continue
    ver = int(m.group(1))
    if ver in versions:
        errors.append("version number %d appears multiple times: %s and %s" % (ver, versions[ver], name))
    versions[ver] = name

if versions:
    all_vers = sorted(versions)
    expected = list(range(all_vers[0], all_vers[-1] + 1))
    if all_vers != expected:
        missing = [v for v in expected if v not in set(all_vers)]
        errors.append("Migration versions are discontinuous: missing %s, existing %s" % (missing, all_vers))
    notes.append("Local migration version %d..%d, %d in total" % (all_vers[0], all_vers[-1], len(all_vers)))

# ---------- 2. SCHEMA_VERSION ----------
with open(DB_FILE, encoding="utf-8") as f:
    db_src = f.read()
m = re.search(r"const val SCHEMA_VERSION = (\d+)", db_src)
schema_ver = int(m.group(1)) if m else None
if schema_ver is None:
    errors.append("SCHEMA_VERSION not found in %s" % DB_REL)
elif versions and schema_ver != max(versions):
    errors.append("SCHEMA_VERSION=%d is inconsistent with the maximum migration version %d" % (schema_ver, max(versions)))

# ---------- 3. The connection between AutoMigration and file-based migration ----------
auto_migs = [
    (int(a), int(b))
    for a, b in re.findall(r"@AutoMigration\s*\(\s*from\s*=\s*(\d+)\s*,\s*to\s*=\s*(\d+)", db_src)
]
auto_migs.sort()
for frm, to in auto_migs:
    if to != schema_ver:
        errors.append("@AutoMigration(from=%d, to=%d) is inconsistent with SCHEMA_VERSION=%d" % (frm, to, schema_ver))
    if to != frm + 1:
        errors.append("@AutoMigration(from=%d, to=%d) must satisfy to = from + 1" % (frm, to))
max_file = max(versions) if versions else None
if auto_migs and max_file is not None and auto_migs[0][0] != max_file:
    errors.append(
        "@AutoMigration starting version %d Must be connected to file-based migration maximum version %d (you can only choose one of the two versions)"
        % (auto_migs[0][0], max_file)
    )

# ---------- 4. Freeze verification has been released ----------
_, tags_out = git(["for-each-ref", "--sort=-creatordate", "--format=%(refname:short)", "refs/tags/v*"])
tags = [t.strip() for t in tags_out.splitlines() if t.strip()]
published_max = 0
tag_schema = {}  # tag -> schema version
for tag in tags:
    rc, content = git(["show", "%s:%s" % (tag, DB_REL)])
    if rc != 0:
        continue
    m = re.search(r"const val SCHEMA_VERSION = (\d+)", content)
    if m:
        tag_schema[tag] = int(m.group(1))
        published_max = max(published_max, int(m.group(1)))

if tags and not tag_schema:
    notes.append("Found v* tag but failed to parse SCHEMA_VERSION in it, skipping published freeze verification")
elif versions and published_max > 0:
    published_content = {}  # version -> (tag, file_name, content)
    for tag in tags:  # It has been sorted in reverse order of creation time, and the one written first contains the latest tag of this version.
        rc, listing = git(["ls-tree", "--name-only", tag, MIGRATIONS_REL + "/"])
        if rc != 0:
            continue
        for line in listing.splitlines():
            name = line.strip().split("/")[-1]
            m = re.match(r"(\d+)_", name)
            if not m:
                continue
            ver = int(m.group(1))
            if ver > published_max or ver in published_content:
                continue  # Only view the published number range, and only take the content of the latest tag
            rc2, content = git(["show", "%s:%s/%s" % (tag, MIGRATIONS_REL, name)])
            if rc2 == 0:
                published_content[ver] = (tag, name, norm(content))
    for ver, name in versions.items():
        if ver in published_content:
            tag, tag_name, tag_content = published_content[ver]
            with open(os.path.join(MIGRATIONS_DIR, name), encoding="utf-8", errors="replace") as f:
                local_content = norm(f.read())
            if local_content != tag_content:
                errors.append(
                    "version %d (%s) has been released (first seen in tag %s, then file %s), but the local content differs:"
                    "Published migrations cannot be modified or reused. If main is not moved back after hotfix merge,"
                    "Please renumber the migration to %d+1 and subsequent consecutive numbers before submitting." % (ver, name, tag, tag_name, published_max)
                )
    notes.append("The upper limit of the released version number (maximum SCHEMA_VERSION for all tags) = %d" % published_max)

# ---------- Output ----------
if errors:
    print("[FAIL] The migration version number reconciliation failed:")
    for e in errors:
        print("  - %s" % e)
    sys.exit(1)
print("[OK] Migration version number reconciliation passed")
for n in notes:
    print("  - %s" % n)