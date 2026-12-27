#!/bin/sh
# Replaces the database with a backup: deploy/restore.sh backups/flowstate-....dump
# The dump is restored beside the current database first, so a bad file changes nothing. The database
# replaced is kept as flowstate_before_restore until the next restore.
set -eu
cd "$(dirname "$0")/.."

file=${1:?which backup? for example: deploy/restore.sh backups/flowstate-20270101T020000Z.dump}
name=$(basename "$file")
[ -f "backups/$name" ] || { echo "there is no backups/$name" >&2; exit 1; }

if [ "${2:-}" != --yes ]; then
	printf 'Replace the database with %s? Anything since then is lost. [yes/no] ' "$name"
	read -r answer
	[ "$answer" = yes ] || exit 1
fi

compose() { docker compose -f compose.prod.yaml "$@"; }
in_db() { compose exec -T backup "$@"; }
sql() { in_db psql -q -v ON_ERROR_STOP=1 -d postgres -c "$1"; }

sql 'drop database if exists flowstate_restoring with (force)'
sql 'create database flowstate_restoring'
in_db pg_restore --exit-on-error -d flowstate_restoring "/backups/$name"

compose stop app
sql 'drop database if exists flowstate_before_restore with (force)'
sql 'alter database flowstate rename to flowstate_before_restore'
sql 'alter database flowstate_restoring rename to flowstate'
compose start app
echo "Restored $name."
