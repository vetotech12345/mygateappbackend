#!/usr/bin/env bash
# Creates (or promotes) the first platform super admin, who then signs in to the admin dashboard with an OTP.
#   /opt/safegate-be/create-super-admin.sh 9876543210 "Owner Name" [+91]
set -euo pipefail
cd "$(dirname "$0")"
mobile=${1:?usage: $0 <mobile> <name> [country code]}
name=${2:?usage: $0 <mobile> <name> [country code]}
cc=${3:-+91}
[[ "$mobile" =~ ^[0-9]{6,15}$ ]] || { echo "mobile must be digits only" >&2; exit 2; }
[[ "$cc" =~ ^\+[0-9]{1,4}$ ]] || { echo "country code must look like +91" >&2; exit 2; }

docker compose --project-name safegate --env-file .env -f docker-compose.hostinger.yml exec -T postgres \
  sh -c 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v mobile="$1" -v name="$2" -v cc="$3"' \
  sh "$mobile" "$name" "$cc" <<'SQL'
INSERT INTO users (id, country_code, mobile, name, status, created_at, updated_at)
VALUES (gen_random_uuid(), :'cc', :'mobile', :'name', 'ACTIVE', now(), now())
ON CONFLICT (country_code, mobile) DO UPDATE SET status = 'ACTIVE', updated_at = now();

INSERT INTO user_roles (user_id, role_code, granted_at)
SELECT id, 'SUPER_ADMIN', now() FROM users WHERE country_code = :'cc' AND mobile = :'mobile'
ON CONFLICT DO NOTHING;

SELECT u.id, u.country_code, u.mobile, u.name, r.role_code
FROM users u JOIN user_roles r ON r.user_id = u.id
WHERE u.country_code = :'cc' AND u.mobile = :'mobile';
SQL
