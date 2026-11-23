# Local Docker backend for mobile development

This workflow runs the complete backend locally with no host JDK or PostgreSQL installation. Docker builds the Kotlin/Spring Boot application with Java 21, starts PostgreSQL 17, runs Flyway V1–V12, validates the schema, and stores database and protected-file data in named Docker volumes.

## Requirements

- Git
- Docker Desktop on Windows/macOS, or Docker Engine plus the Compose v2 plugin on Linux
- PowerShell on Windows or Bash on Linux/macOS

Docker must be running before starting the script.

## Build, update, and run

From the repository root on Windows:

```powershell
.\scripts\docker-local.ps1
```

On Linux/macOS:

```bash
./scripts/docker-local.sh
```

By default each script:

1. refuses to update a checkout containing local changes;
2. fetches and fast-forward-pulls `main`;
3. creates `.env.docker.local` with cryptographically random database and JWT secrets when it does not exist;
4. validates `docker-compose.local.yml`;
5. rebuilds `lenny-backend:local` when source or dependencies changed;
6. starts PostgreSQL and waits for it to become healthy;
7. starts the API, lets Flyway apply pending migrations, and waits for `/actuator/health` to report `UP`.

The generated `.env.docker.local` file is ignored by Git. Do not share or commit it. It is retained across updates so existing refresh sessions remain valid.

To enable Brevo email verification, add these variables to your own `.env.docker.local`, then rerun the startup script. Get the API key from your team's approved secret store. Use a sender verified in the same Brevo account.

```dotenv
BREVO_API_KEY=
BREVO_FROM_EMAIL=
BREVO_FROM_NAME=Lenny
```

Team members using their own Brevo accounts can set their own key and verified sender. The backend reads these settings when the container starts.

For phone OTP, the local Docker backend uses the TextBee URL and the existing `tera` adapter. Add the key and device ID from the same TextBee account to `.env.docker.local`, then rerun the startup script.

```dotenv
TERA_SMS_API_KEY=
TERA_SMS_DEVICE_ID=
```

If your credentials were issued by another compatible gateway, set `TERA_SMS_BASE_URL` to that gateway's base URL in the same file.

Do not delete `.env.docker.local` while keeping the PostgreSQL volume: a regenerated database password will no longer match that existing database. If the file is lost, reset the local volumes as described below and let the script create a fresh environment.

To update from another branch:

```powershell
.\scripts\docker-local.ps1 -Branch feature-name
```

```bash
./scripts/docker-local.sh --branch feature-name
```

To build the current checkout without fetching or switching branches:

```powershell
.\scripts\docker-local.ps1 -SkipUpdate
```

```bash
./scripts/docker-local.sh --skip-update
```

For a clean dependency/image rebuild, add `-NoCache` on Windows or `--no-cache` on Linux/macOS.

## URLs for mobile clients

The host port defaults to `8082` and can be changed through `BACKEND_PORT` in `.env.docker.local`.

| Client | API base URL |
| --- | --- |
| Host browser/Postman | `http://localhost:8082` |
| Android Studio emulator | `http://10.0.2.2:8082` |
| iOS Simulator | `http://localhost:8082` |
| Physical phone on the same network | `http://<developer-computer-LAN-IP>:8082` |

For a physical device, allow inbound TCP port `8082` in the developer computer's firewall and confirm the network does not isolate Wi-Fi clients. Do not expose this local stack to the public internet.

Useful browser endpoints:

- Swagger UI: `http://localhost:8082/swagger-ui.html`
- OpenAPI: `http://localhost:8082/v3/api-docs`
- Health: `http://localhost:8082/actuator/health`

## Logs and status

```powershell
docker compose --file docker-compose.local.yml --env-file .env.docker.local ps
docker compose --file docker-compose.local.yml --env-file .env.docker.local logs --follow backend
```

The same commands work in Bash. Press `Ctrl+C` to stop following logs; the containers continue running.

## Stop or reset

Stop containers while preserving the database and uploaded files:

```powershell
docker compose --file docker-compose.local.yml --env-file .env.docker.local down
```

To permanently delete only this stack's PostgreSQL and protected-storage volumes:

```powershell
docker compose --file docker-compose.local.yml --env-file .env.docker.local down --volumes
```

The `--volumes` command deletes all locally registered accounts, sessions, application data, and uploaded test files for this Docker stack. It is not needed when updating to a new backend version.
