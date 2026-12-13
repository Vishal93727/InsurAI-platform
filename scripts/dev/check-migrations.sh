#!/usr/bin/env bash
# Applies every Flyway migration, in order, to a throwaway PostgreSQL database and then runs the V4 constraint
# checks (each "must be rejected" case asserts the specific constraint that fired). Needs psql and a server:
#   PGHOST/PGUSER/PGPASSWORD as usual; creates and drops the database "claimflow_migration_check".
set -euo pipefail
cd "$(dirname "$0")/../.."
DB=claimflow_migration_check
psql -qd postgres -c "drop database if exists $DB" -c "create database $DB"
for f in backend/src/main/resources/db/migration/V*.sql; do
  psql -q -v ON_ERROR_STOP=1 -d $DB -f "$f" >/dev/null && echo "applied $(basename "$f")"
done
psql -d $DB -f backend/src/test/sql/v4_constraints_check.sql 2>&1 | grep -E "^ ?(PASS|FAIL|summary)" | sed 's/^ *//' | sort -u
psql -qd postgres -c "drop database $DB"
