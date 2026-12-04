#!/usr/bin/env bash
# 22:30 IST, weekdays. A copy of the database, keeping the newest five.
#
# After the day's last writes (the evening batch, then flows.sh at 22:00), sqlite3's own .backup takes a consistent copy
# while anything else may still be reading or writing: the database is in WAL mode, and the copy is one snapshot of it.
# The copy is switched to a rollback journal so it is a single self-contained file, checked with quick_check, and only
# then given its dated name, data/backups/stock-analyzer-YYYY-MM-DD.db (a second run the same day replaces the first).
# Then every dated copy but the newest BACKUP_KEEP (5) is deleted. A copy that cannot be made or fails its check is thrown
# away and the older ones are all kept. Copies made by hand (data/stock-analyzer.db.before-*, .backup-*) live outside
# data/backups and are never touched.
#
# Needs no jar and no login: only the sqlite3 that comes with macOS.
# BACKUP_DB, BACKUP_DIR and BACKUP_KEEP move the database, the folder and the count, for a test.
# Output: logs/backup/backup-YYYY-MM-DD.log, and .err.log, unless run from a terminal.

set -uo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/dated-logs.sh"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
DB="${BACKUP_DB:-$ROOT/data/stock-analyzer.db}"
DIR="${BACKUP_DIR:-$ROOT/data/backups}"
KEEP="${BACKUP_KEEP:-5}"
use_dated_logs backup

log() {
  echo "$(date '+%F %T') $*"
}

if [[ ! -f "$DB" ]]; then
  log "FAILED: no database at $DB"
  exit 1
fi
if [[ ! "$KEEP" =~ ^[1-9][0-9]*$ ]]; then
  log "FAILED: BACKUP_KEEP must be a whole number above 0, not '$KEEP'"
  exit 1
fi
mkdir -p "$DIR"
TARGET="$DIR/stock-analyzer-$(date '+%F').db"
PARTIAL="$DIR/.stock-analyzer-$(date '+%F').db.partial"

discard() {
  rm -f "$PARTIAL" "$PARTIAL-journal" "$PARTIAL-wal" "$PARTIAL-shm"
}

log "database backup: $DB -> $TARGET"
discard
# .timeout waits out a writer holding the lock (the jobs' own writes take well under a second).
if ! sqlite3 "$DB" ".timeout 30000" ".backup '$PARTIAL'"; then
  discard
  log "FAILED: sqlite3 could not copy the database; the older backups are kept"
  exit 1
fi
if ! sqlite3 "$PARTIAL" "PRAGMA journal_mode=DELETE;" >/dev/null; then
  discard
  log "FAILED: could not make the copy a single file; the older backups are kept"
  exit 1
fi
CHECK="$(sqlite3 -readonly "$PARTIAL" "PRAGMA quick_check;" 2>&1)"
if [[ "$CHECK" != "ok" ]]; then
  discard
  log "FAILED: the copy failed its check (${CHECK:0:200}); the older backups are kept"
  exit 1
fi
rm -f "$PARTIAL-wal" "$PARTIAL-shm"
mv -f "$PARTIAL" "$TARGET"
log "   ok: $(basename "$TARGET"), $(( $(stat -f%z "$TARGET" 2>/dev/null || stat -c%s "$TARGET") / 1048576 )) MB"

# The newest KEEP dated copies stay; the names sort by date.
ls -1 "$DIR" | grep -E '^stock-analyzer-[0-9]{4}-[0-9]{2}-[0-9]{2}\.db$' | sort -r | tail -n +"$((KEEP + 1))" |
  while IFS= read -r old; do
    rm -f "$DIR/$old"
    log "   removed $old (only the newest $KEEP are kept)"
  done
log "backups held: $(ls -1 "$DIR" | grep -cE '^stock-analyzer-[0-9]{4}-[0-9]{2}-[0-9]{2}\.db$')"
