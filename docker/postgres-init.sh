#!/bin/bash
# Creates separate databases for each service on PostgreSQL first boot

set -e

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" <<-EOSQL
    CREATE DATABASE ajfhir_hapi    OWNER $POSTGRES_USER;
    CREATE DATABASE ajfhir_auth    OWNER $POSTGRES_USER;
    CREATE DATABASE ajfhir_consent OWNER $POSTGRES_USER;
EOSQL

echo "Databases created: ajfhir_hapi, ajfhir_auth, ajfhir_consent"
