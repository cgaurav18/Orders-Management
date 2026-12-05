#!/bin/sh
# Runs once on first container start (docker-entrypoint-initdb.d).
# Principle of least privilege:
#   fulfillment_owner – owns the schema, used only by Flyway migrations
#   fulfillment_app   – runtime user, DML only (no DDL, no TRUNCATE, no DROP)
set -eu

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" <<-SQL
  CREATE ROLE ${DB_OWNER_USER} LOGIN PASSWORD '${DB_OWNER_PASSWORD}';
  CREATE ROLE ${DB_APP_USER}   LOGIN PASSWORD '${DB_APP_PASSWORD}';

  REVOKE ALL ON DATABASE ${POSTGRES_DB} FROM PUBLIC;
  GRANT CONNECT ON DATABASE ${POSTGRES_DB} TO ${DB_OWNER_USER}, ${DB_APP_USER};

  REVOKE CREATE ON SCHEMA public FROM PUBLIC;
  ALTER SCHEMA public OWNER TO ${DB_OWNER_USER};
  GRANT USAGE ON SCHEMA public TO ${DB_APP_USER};

  -- every table/sequence the owner creates later is automatically usable by the app user
  ALTER DEFAULT PRIVILEGES FOR ROLE ${DB_OWNER_USER} IN SCHEMA public
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO ${DB_APP_USER};
  ALTER DEFAULT PRIVILEGES FOR ROLE ${DB_OWNER_USER} IN SCHEMA public
    GRANT USAGE, SELECT ON SEQUENCES TO ${DB_APP_USER};
SQL
