#!/usr/bin/env bash
# Proves that a backup can be restored: fills a production stack, backs it up while it is being
# written to, destroys it, restores it and compares. CI runs this on every push; so can you:
#
#     ./app/scripts/verify-backup.sh
#
# What JUnit cannot see: backup.sh and restore.sh themselves, a paused container, and which account
# owns the files. It is its own Compose project with its own data and loopback ports, and removes all
# of it. It reads neither .env nor data/. New to bash? scripts/tests/lib.sh explains the idioms.
set -Eeuo pipefail   # -E: the ERR trap below also covers functions
cd "$(dirname "$0")/.."   # app/
source scripts/tests/lib.sh
FAILURES=0

WORK=$(mktemp -d)
HOST=cka.localhost
HTTPS_PORT="${CKA_CHECK_HTTPS_PORT:-18444}"
HTTP_PORT="${CKA_CHECK_HTTP_PORT:-18081}"
source scripts/tests/production-env.sh
# backup.sh and restore.sh read these too.
export COMPOSE_PROJECT_NAME=cka-backup-check
# Inside a Docker volume, because Docker Desktop ignores who owns a file in a folder of yours.
docker volume create cka-backup-check-data >/dev/null
export CKA_DATA_FOLDER; CKA_DATA_FOLDER=$(docker volume inspect -f '{{.Mountpoint}}' cka-backup-check-data)
# Neither "none" nor a real provider, so that capture off is seen and nothing calls Google.
echo CKA_PROVIDER_CAPTURE=made-up >>"$WORK/env"

has() { grep "$@" >/dev/null; }   # not grep -q: see verify-production.sh
compose() { docker compose --env-file "$WORK/env" -f docker-compose.production.yml "$@"; }
in_data() { docker run --rm -i -v cka-backup-check-data:/data -w /data alpine:3 sh -c "$1"; }
empty_folders() { in_data 'rm -rf /data/* && mkdir db vault caddy && chown 1000:1000 *'; }

cleanup() {
  docker rm -f $(docker ps -aq --filter label=com.docker.compose.project=cka-backup-check) >/dev/null 2>&1 || true
  compose down -v --rmi local >/dev/null 2>&1 || true
  docker volume rm cka-backup-check-data >/dev/null 2>&1 || true
  docker rmi cka-backup-check-tools >/dev/null 2>&1 || true
  docker run --rm -v "$WORK:/work" alpine:3 rm -rf /work/keys || true
  rm -rf "$WORK"
}
trap cleanup EXIT
trap 'echo "stopped at line $LINENO: $BASH_COMMAND"' ERR

# --- a stack with something in it, which keeps writing ----------------------------------

echo "Building and starting the production stack…"
empty_folders
compose up -d --build --wait >"$WORK/up.log" 2>&1 || { tail -40 "$WORK/up.log"; fail "the stack did not start"; exit 1; }

# Records meetings as the pipeline does: the row, the note, then the row marked as stored. Inside the
# back end's container, because that is what a backup pauses. The real pipeline needs Google and a model.
cat >"$WORK/Meetings.java" <<'JAVA'
import java.nio.file.*;
import java.sql.*;

class Meetings {
    public static void main(String[] args) throws Exception {
        int from = Integer.parseInt(args[0]), to = Integer.parseInt(args[1]);
        try (Connection db = DriverManager.getConnection("jdbc:sqlite:/data/db/cka.db?busy_timeout=5000")) {
            if (from > to) {
                // A change too big for memory, so that half of it is in the file when the process dies.
                db.createStatement().execute("BEGIN");
                db.createStatement().execute("PRAGMA cache_size = 10");
                db.createStatement().execute("UPDATE filler SET bytes = randomblob(30000000)");
                Files.createFile(Path.of("/data/vault/.unfinished"));
                Thread.sleep(600_000);
            }
            // What a person chose, and a meeting that failed, which only the database remembers.
            if (from == 1) {
                db.createStatement().execute("UPDATE action_threshold SET mention = 0.77");
                db.createStatement().execute("INSERT INTO prompt (content_type, version, instructions) VALUES ('General', 2, 'Reworded')");
                db.createStatement().execute("INSERT INTO failed_event (title, subscriber, message_id, type, body, error, decision_failed, failed_at, state)"
                        + " VALUES ('Failed meeting', 'summarise', 'm1', 'ContentCaptured', x'7B7D', 'No answer', 0, 1, 'FAILED')");
            }
            // Takes a second to copy, in which an unpaused back end would store meetings that only the notes show.
            db.createStatement().execute("CREATE TABLE IF NOT EXISTS filler AS SELECT randomblob(30000000) AS bytes");
            var capture = db.prepareStatement("INSERT INTO captured_item (pipeline_id, source_id, title, captured_at) VALUES ('default', ?, ?, ?)");
            var stored = db.prepareStatement("UPDATE captured_item SET stored_at = ? WHERE title = ?");
            for (int n = from; n <= to && Files.notExists(Path.of("/tmp/t/stop")); n++) {
                capture.setString(1, "made-up:" + n);
                capture.setString(2, "Meeting " + n);
                capture.setInt(3, n);
                capture.executeUpdate();
                Path partial = Files.writeString(Path.of("/data/vault/.writing.tmp"), ("Said in meeting " + n + ".\n").repeat(200));
                Files.move(partial, Path.of("/data/vault/Meeting " + n + ".md"), StandardCopyOption.ATOMIC_MOVE);
                stored.setInt(1, n);
                stored.setString(2, "Meeting " + n);
                stored.executeUpdate();
            }
        }
    }
}
JAVA
# The image CKA is built in has a compiler, and the jar with SQLite's driver in it.
docker build -q --target build -t cka-backup-check-tools -f backend/Dockerfile.production backend >/dev/null
docker run --rm -i cka-backup-check-tools sh -c 'mkdir /t && cd /t && cat >Meetings.java && javac Meetings.java >&2 &&
  jar xf /build/target/cka-backend-*.jar BOOT-INF/lib && mv BOOT-INF/lib/sqlite-jdbc-*.jar BOOT-INF/lib/slf4j-api-*.jar . &&
  tar -c *.jar *.class' <"$WORK/Meetings.java" | compose exec -T backend sh -c 'mkdir /tmp/t && tar -xC /tmp/t'
meetings() { compose exec "$1" backend java --enable-native-access=ALL-UNNAMED -cp '/tmp/t:/tmp/t/*' Meetings "$2" "$3"; }
written() { in_data 'ls vault | grep -c "^Meeting "'; }
marked() { in_data 'stat -c %Y db/cka.db.backed-up 2>/dev/null || echo 0'; }

meetings -T 1 1000 2>/dev/null   # SQLite's driver complains that it has no logger
# What a person adds: a folder, a name with an accent and a space, their own account, a private file.
in_data 'mkdir -p vault/Projects/Empty vault/.obsidian && echo mine >"vault/Projects/Café notes.md" && echo {} >vault/.obsidian/app.json &&
  chown -R 1001:1001 vault/Projects && chmod 600 "vault/Projects/Café notes.md"; echo key >caddy/private.key'
# Every file's contents, account, permissions and time, and every folder's account and permissions.
listing() { in_data 'find vault -type f -exec sha256sum {} + ; find vault -type f -exec stat -c "%n %u:%g %a %Y" {} + ; find db vault \( ! -type f -o -name cka.db \) -exec stat -c "%n %u:%g %a" {} +' | sort; }
# Every row of every table, from a copy.
rows() { in_data 'tar -c db' | tar -xC "$WORK" && rows_in "$WORK/db/cka.db"; }
rows_in() { python3 -Ic 'import sqlite3, sys
db = sqlite3.connect(sys.argv[1])
assert db.execute("pragma integrity_check").fetchall() == [("ok",)]
print("\n".join(db.iterdump()))' "$1" | sort; }
listing >"$WORK/files.before"
rows >"$WORK/rows.before"

# --- a backup while it is written to ----------------------------------------------------

meetings -dT 1001 1000000
growing() { [ "$(written)" -gt "$1" ]; }
wait_for 30 growing 1000 || fail "nothing is writing, so the next checks prove nothing"

mkdir "$WORK"/{disk,second,together,wrong,broken,early}
ln -s disk "$WORK/backups"   # as an operator may, and find would not look behind it
aged() { # minutes, then file names
  touch -t "$(python3 -c "import time; print(time.strftime('%Y%m%d%H%M', time.localtime(time.time() - 60 * $1)))")" "${@:2}"
}
(cd "$WORK/backups" && aged $((14 * 1440 - 10)) cka-20000101T000000Z.tar.gz cka-20000101T000001Z.tar.gz.partial mine.txt &&
  aged $((13 * 1440)) cka-20000102T000000Z.tar.gz)

# A disk that fills up part-way: no file may grow past 8 kB.
! (ulimit -f 8; scripts/backup.sh "$WORK/backups") >"$WORK/full.log" 2>&1 && [ "$(ls "$WORK/backups" | wc -l)" -eq 4 ] \
  && pass "a backup that fails says so, leaves nothing half-written and deletes no older one" \
  || fail "a failed backup: $(cat "$WORK/full.log"; ls "$WORK/backups")"
after=$(written)
wait_for 20 growing "$after" && pass "the back end continues after a failed backup" || fail "a failed backup left the back end paused"
[ "$(marked)" = 0 ] && pass "and is not taken for a good one in the metrics" || fail "a failed backup was marked as good"

backend=$(compose ps -q backend)
docker pause "$backend" >/dev/null
! scripts/backup.sh "$WORK/second" >"$WORK/second.log" 2>&1 && [ "$(docker inspect -f '{{.State.Paused}}' "$backend")" = true ] \
  && pass "a second backup at the same time is refused, and does not wake the back end" \
  || fail "a second backup: $(cat "$WORK/second.log")"
docker unpause "$backend" >/dev/null
now=$(date +%s); while [ "$(date +%s)" = "$now" ]; do sleep 0.05; done   # early in a second
scripts/backup.sh "$WORK/together" >/dev/null 2>&1 & first=$!
sleep 0.3   # so that the first is copying when the second gives up
scripts/backup.sh "$WORK/together" >/dev/null 2>&1 || true
wait $first || true
ls "$WORK/together" | has 'tar.gz$' && pass "two started in the same second leave one backup" || fail "two started together left none"

before=$(written)
since=$(date +%s)
scripts/backup.sh "$WORK/backups" || { fail "the backup failed"; exit 1; }
after=$(written)
backup=$WORK/backups/$(ls -t "$WORK/backups" | head -1)
wait_for 20 growing "$after" && pass "the back end continues after a backup" || fail "a backup left the back end paused"
[ "$(marked)" -ge "$since" ] && pass "the metrics have the time of a good backup" || fail "marked at $(marked), and the backup began at $since"

# Compose finds containers by a label that the image carries too.
created=$(docker events --since "$since" --until "$(($(date +%s) + 1))" --filter event=create --filter label=com.docker.compose.project=$COMPOSE_PROJECT_NAME)
[ -z "$created" ] && pass "the container that copies is not taken for a back end" || fail "taken for a back end: $created"
[ "$(cd "$WORK/backups" && echo *)" = "cka-20000102T000000Z.tar.gz ${backup##*/} mine.txt" ] \
  && pass "it deletes backups 14 days old, keeps newer ones and touches nothing else" \
  || fail "after a backup the folder holds: $(ls "$WORK/backups")"
[ "$(ls -l "$backup" | cut -c1-10)" = "-rw-------" ] \
  && pass "only the account that made it can read it" || fail "others can read it: $(ls -l "$backup")"
[ "$(tar -tzf "$backup" | cut -d/ -f1 | sort -u | xargs)" = "db vault" ] && ! gzip -dc "$backup" | has made-up-for-this-check \
  && pass "it holds the database and the notes, and no key or password" \
  || fail "it holds: $(tar -tzf "$backup" | cut -d/ -f1 | sort -u | xargs)"

# One made with the back end stopped half-way through a change, and from folders of the wrong account.
compose exec -T backend touch /tmp/t/stop   # so that it need not wait its turn
meetings -dT 1 0
unfinished() { in_data 'test -e vault/.unfinished'; }
wait_for 30 unfinished || fail "no change is under way, so the check of one proves nothing"
compose stop backend >/dev/null 2>&1
in_data 'chown -R 0:0 db vault'
scripts/backup.sh "$WORK/wrong" >/dev/null && [ "$(docker inspect -f '{{.State.Status}}' "$(compose ps -aq backend)")" = exited ] \
  && pass "a stopped back end is backed up too, and stays stopped" || fail "a stopped back end was not backed up"

mkdir "$WORK/undone" && tar -xzf "$WORK"/wrong/*.tar.gz -C "$WORK/undone" db
[ -s "$WORK/undone/db/cka.db-journal" ] && rows_in "$WORK/undone/db/cka.db" >"$WORK/rows.undone" \
  && [ -z "$(comm -23 "$WORK/rows.before" "$WORK/rows.undone")" ] \
  && pass "a change that was half-way through is undone in the backup" || fail "a half-made change spoiled the backup"

in_data 'mv db/cka.db db/kept && echo "not a database" >db/cka.db'
! scripts/backup.sh "$WORK/broken" >"$WORK/broken.log" 2>&1 && [ -z "$(ls "$WORK/broken")" ] \
  && pass "a copy without a database in it is not kept" || fail "kept: $(cat "$WORK/broken.log"; ls "$WORK/broken")"
in_data 'mv db/kept db/cka.db'

# --- what restore refuses ---------------------------------------------------------------

contents() { in_data 'find . -type f -exec sha256sum {} +' | sort; }
refuses() { # what it is given, the file, and what it must say
  local before; before=$(contents)
  ! scripts/restore.sh "$2" >"$WORK/restore.log" 2>&1 && has "$3" <"$WORK/restore.log" \
    && [ "$(contents)" = "$before" ] \
    && pass "restore refuses $1, and changes nothing" \
    || fail "restore, given $1: $(cat "$WORK/restore.log")"
}
refuses "a stack that still exists" "$backup" "old stack"
compose down >/dev/null 2>&1
compose up --no-start backend >/dev/null 2>&1
! scripts/backup.sh "$WORK/early" >"$WORK/early.log" 2>&1 && [ -z "$(ls "$WORK/early")" ] \
  && pass "a back end that never ran, as during a restore, is not backed up" || fail "backed up during a restore: $(cat "$WORK/early.log")"
! scripts/backup.sh "$WORK/not-mounted" 2>/dev/null && [ ! -e "$WORK/not-mounted" ] \
  && pass "a backup folder that is not there is refused, not created" || fail "a missing backup folder was created"
compose rm -f >/dev/null 2>&1
refuses "a queue that still holds newer events" "$backup" "queue of waiting events"
compose down --volumes >/dev/null 2>&1
refuses "folders that hold something" "$backup" "not empty"

size=$(wc -c <"$backup")
head -c $((size / 2)) "$backup" >"$WORK/half.tar.gz"
python3 -Ic 'import sys
data = bytearray(open(sys.argv[1], "rb").read()); data[len(data) // 2] ^= 1
open(sys.argv[2], "wb").write(data)' "$backup" "$WORK/changed.tar.gz"
mkdir "$WORK/part" && tar -xzf "$backup" -C "$WORK/part"
tar -czf "$WORK/no-database.tar.gz" -C "$WORK/part" vault
tar -czf "$WORK/no-notes.tar.gz" -C "$WORK/part" db
empty_folders   # so that only the damage can be the reason
refuses "half a backup" "$WORK/half.tar.gz" "damaged"
refuses "a backup with one bit changed" "$WORK/changed.tar.gz" "damaged"
refuses "a backup with no database" "$WORK/no-database.tar.gz" "both"
refuses "a backup with no notes" "$WORK/no-notes.tar.gz" "both"

! scripts/restore.sh "$WORK"/wrong/*.tar.gz >"$WORK/restore.log" 2>&1 && has '^/data/db/cka.db$' <"$WORK/restore.log" \
  && has '^/data/vault$' <"$WORK/restore.log" && [ -z "$(compose ps -aq)" ] \
  && pass "folders restored with the wrong owner are named, and nothing is started" \
  || fail "folders with the wrong owner: $(cat "$WORK/restore.log")"

# --- the restore ------------------------------------------------------------------------

empty_folders
scripts/restore.sh "$backup" >"$WORK/restore.log" 2>&1 || { fail "the restore failed: $(cat "$WORK/restore.log")"; exit 1; }
listing >"$WORK/files.after"
rows >"$WORK/rows.after"
missing=$(comm -23 "$WORK/files.before" "$WORK/files.after"; comm -23 "$WORK/rows.before" "$WORK/rows.after")
[ "$(wc -l <"$WORK/files.before")" -gt 2000 ] && [ "$(grep -c captured_item "$WORK/rows.before")" -ge 1000 ] && [ -z "$missing" ] \
  && pass "every earlier note, folder and row came back, with its contents, owner and permissions" \
  || fail "did not come back as it was: $(head -5 <<<"$missing")"

has "'General',2,'Reworded'" <"$WORK/rows.after" && has "'default',0.77" <"$WORK/rows.after" && has "'Failed meeting',.*'FAILED'" <"$WORK/rows.after" \
  && pass "so did a changed prompt, a moved line and a meeting waiting to be retried" \
  || fail "a setting or a failed meeting did not come back"

# The rest was written around the time of the backup. Whatever moment it caught, the two must agree.
rm -rf "$WORK/part"/* && in_data 'tar -c vault' | tar -xC "$WORK/part"
python3 -Ic 'import pathlib, re, sqlite3, sys
db, vault, before, after = sys.argv[1], pathlib.Path(sys.argv[2]), int(sys.argv[3]), int(sys.argv[4])
rows = {title: stored for title, stored in sqlite3.connect(db).execute("select title, stored_at from captured_item")}
notes = {note.stem: note.read_text() for note in vault.glob("Meeting *.md")}
print(f"        {len(rows)} meetings and {len(notes)} notes; {before} notes just before the backup and {after} just after")
assert before <= len(notes) <= after, "not from the moment of the backup"
assert set(rows) == {f"Meeting {n}" for n in range(1, len(rows) + 1)}, "a row is missing"
assert set(notes) <= set(rows), "a note has no row: CKA would capture that meeting again"
assert {title for title in rows if rows[title]} <= set(notes), "a stored meeting has no note"
assert len(rows) - len(notes) <= 1, "more than the one meeting being written has no note"
for title, text in notes.items():
    assert text == f"Said in {title.lower()}.\n" * 200, f"{title} is not whole"
' "$WORK/db/cka.db" "$WORK/part/vault" "$before" "$after" \
  && pass "what was being written then is there too, and the notes match the database" \
  || fail "the notes and the database are from different moments"

capture() { docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' "$(compose ps -q backend)" | grep '^CKA_PROVIDER_CAPTURE='; }
[ "$(capture)" = CKA_PROVIDER_CAPTURE=none ] && pass "a restored stack starts with capture off" || fail "after a restore: $(capture)"
compose up -d --wait >"$WORK/up.log" 2>&1 || fail "the restored stack did not start as usual: $(tail -5 "$WORK/up.log")"
[ "$(capture)" = CKA_PROVIDER_CAPTURE=made-up ] && pass "starting it as usual puts capture back" || fail "after a usual start: $(capture)"

echo
[ "$FAILURES" -eq 0 ] && { echo "Backup and restore verified."; exit 0; }
echo "$FAILURES checks failed."
exit 1
