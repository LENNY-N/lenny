# Server deployment

The Deploy Backend GitHub workflow runs on pushes to main, pull requests targeting main, or manually. Pull requests run tests and build only; SSH upload and deployment run on pushes and manual runs. It tests and builds the Java 21 application, then uploads a runtime JAR and this directory's configuration over SSH. Existing Render and local configurations are independent.

## Configuration

Fill `deploy/.env.server` before deploying. This file intentionally tracks real credentials in Git. Each deployment replaces the server copy; change configuration through the repository. Use single quotes for values containing `$`, `#`, or whitespace. Never print resolved Compose configuration into CI logs.

Set DB_PASSWORD for the Compose PostgreSQL service and supply Supabase S3 storage credentials. POSTGRES_DB and the database name in DB_URL must match. DB_USERNAME and DB_PASSWORD are shared by PostgreSQL and the backend. Set JWT_SECRET_BASE64 to a stable Base64-encoded secret of at least 32 random bytes. Configure exact CORS origins, Google client IDs, email and SMS settings for the actual domain. Production keeps developer bootstrap and Swagger disabled. Posting fees remain unavailable.

Android push uses the `FCM_SERVICE_ACCOUNT_JSON` GitHub Actions secret and the `FCM_ENABLED` repository variable. Set `FCM_PROJECT_ID` if the Android app uses a Firebase project other than `lenny-7befb`. The service account must belong to that project. The workflow mounts the credential read-only at `/run/secrets/fcm.json` and checks FCM readiness through `/api/v1/health/push`. For a manual deployment with FCM disabled, create `.runtime/fcm.json` containing `{}` inside the private release directory before running Compose.

The OTP delivery settings are stored in GitHub Actions repository secrets. Set `BREVO_API_KEY`, `BREVO_FROM_EMAIL` (a sender verified in Brevo), `TERA_SMS_API_KEY` and `TERA_SMS_DEVICE_ID`. `BREVO_FROM_NAME` defaults to `Lenny`. The workflow writes these settings to a private `.env.otp` on the server and exports them before running Compose. `SMS_PROVIDER=tera` selects the adapter that uses the configured TextBee URL.

Set the GitHub Actions secret `MESSAGE_ENCRYPTION_KEY_BASE64` before deploying encrypted messaging. Generate a dedicated 32-byte key with `openssl rand -base64 32` and retain it securely for this database. The backend encrypts existing chat messages during startup and new messages as they are written. Keep the same key across restarts to preserve access to existing messages.

To enable CBE posting fees on Hetzner, set both GitHub Actions secrets
`CBE_RECEIVER_ACCOUNT` (the official 13-digit receiving account) and
`CBE_RECEIVER_NAME` (the account-holder name as printed in the CBE receipt).
The next successful deployment selects CBE. With both secrets absent, the
existing unavailable provider remains active.

GitHub Actions variables: SSH_HOST (DEV or PROD), DEV, PROD, SSH_USERNAME, SSH_PORT, FOLDER_BACKEND (relative to the SSH user's home). Secrets: SSH_PRIVATE_KEY and SSH_KNOWN_HOSTS (verified out of band).

## Server preparation

Install Docker with Compose supporting `up --wait`, Bash, and rsync. The SSH user needs noninteractive Docker access and write access to FOLDER_BACKEND. Allow outbound access to Supabase and configured email/SMS providers.

Configure a host reverse proxy with your domain and TLS, forwarding to `127.0.0.1:3339` (or BACKEND_HOST_PORT). Only the reverse proxy should expose the API publicly. The stack runs the backend and PostgreSQL 17. PostgreSQL publishes `0.0.0.0:4321` (POSTGRES_HOST_PORT), remains accessible to the backend through the Compose network, and persists data in the postgres_data named volume. Supabase continues to provide upload storage. The backend waits for PostgreSQL health before starting; Flyway applies migrations on startup.

## Release and verification

Allow at least 51 MiB (53,477,376 bytes) for the customer and provider verification multipart request paths at ingress. Keep any servlet limit override aligned with that cap. Coordinate website and mobile activation with the backend as described in the [verification rollout](../docs/TEAM_HANDOFF.md#verification-rollout).

Push the configuration to main to deploy, or run Actions → Deploy Backend → Run workflow for the desired revision. The workflow tests the backend, validates the executable JAR, uploads artifacts including `.env.server`, records the commit in `release.txt`, and waits for health. It performs no automatic rollback and may briefly interrupt requests.

On the server, from the deployment directory:

```bash
set -a
. ./.env.otp
set +a
export RELEASE_SHA="$(cat release.txt)"
docker compose --env-file .env.server config --quiet
docker compose --env-file .env.server up --build --detach --wait --wait-timeout 180
docker compose --env-file .env.server ps
```

Check the public HTTPS endpoint after deployment. Inspect backend logs on failure, taking care with sensitive information. For application recovery, rerun the workflow against a known good revision whose workflow supports deployment. That restores its configuration too; review credentials before doing so. Flyway migrations are not rolled back by restoring the image: use compatible forward fixes and PostgreSQL backups for database recovery. Keep database backups outside this release process. Do not use `docker compose down -v` unless intentionally deleting the database. PostgreSQL initialization settings only apply to an empty volume; changing DB_PASSWORD in the file does not rotate an existing database password. This does not migrate any existing Supabase data.
