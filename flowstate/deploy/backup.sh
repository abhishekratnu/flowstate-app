#!/bin/sh
# Writes a dump of the database at 02:00 UTC every night, and once on starting. "now" writes one and ends.
# The encryption key is not in the database, so it is not in these files: keep it somewhere else.
set -eu
umask 077

backup() {
	file=/backups/flowstate-$(date -u +%Y%m%dT%H%M%SZ).dump
	# written under another name, so that a half-written file is never taken for a backup
	if ! pg_dump -Fc -f "$file.part" flowstate; then
		rm -f "$file.part"
		echo "backup FAILED" >&2
		return 1
	fi
	mv "$file.part" "$file"
	echo "wrote $file"
}

if [ "${1:-}" = now ]; then
	backup
	exit
fi

trap 'exit 0' TERM INT
while true; do
	# old ones are only removed once there is a new one
	if backup; then
		find /backups -name 'flowstate-*.dump' -mtime +14 -delete
	fi
	now=$(date -u +%s)
	next=$((now - now % 86400 + 2 * 3600))
	[ "$next" -gt "$now" ] || next=$((next + 86400))
	sleep $((next - now)) &
	wait $!
done
