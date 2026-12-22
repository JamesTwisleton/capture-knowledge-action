#!/usr/bin/env bash
# Prints docs/prd/meeting-script.md with the demo repository's real issue numbers in it (T22).
# Run it after the issues are seeded:
#
#   app/scripts/fill-meeting-script.sh JamesTwisleton/cka-demo > ~/Desktop/meeting-script.md
#
# Reads GitHub through `gh`, with your own login. Writes nothing to it.
set -euo pipefail
repo=${1:?usage: fill-meeting-script.sh owner/repo}
cd "$(dirname "$0")/../backend"

./mvnw -q compile >&2
classpath=$(./mvnw -q dependency:build-classpath -Dmdep.outputFile=/dev/stdout 2>/dev/null | tail -1)
gh issue list --repo "$repo" --state all --limit 1000 --json number,title \
  | "${JAVA_HOME:+$JAVA_HOME/bin/}java" -cp "target/classes:$classpath" \
      com.cka.demo.MeetingScript ../../docs/prd/meeting-script.md
