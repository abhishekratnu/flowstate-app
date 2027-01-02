# Flowstate

A workflow automation tool, built from scratch: as close to Zapier and n8n as possible, on a smaller scale.
A workflow is one trigger (webhook, schedule, polling or manual) plus a graph of steps, with branching,
merging and loops over lists. Workflows are built in a visual editor and stored, versioned, in Postgres,
with YAML import and export.
It runs on one server. Today there is one user (the owner). Agreed on 2026-12-31: anyone will be able to
create an account (milestones 16 to 21 in `PLAN.md`). 16 to 19 are done; sign-up stays closed until the
owner has approved the terms and privacy pages (stage E).

## Stack

- Spring Boot 4.2, Java (version set in `pom.xml`), Maven (`./mvnw`)
- Postgres, Flyway
- db-scheduler for the job queue
- Spring Security OAuth2 client
- React with React Flow and TypeScript (Vite) for the editor, in the sibling folder `../flowstate-frontend`.
  Maven builds it into the app and runs its tests

## Rules

### Webhooks

- Endpoint: `POST /hooks/{long random id}`.
- Verify the signature on the raw body, in constant time, before parsing. Reject stale timestamps. Where an app signs
  none (GitHub, Instagram), know the event by its signature instead, so a repeat is not run again.
- Store each event ID once.
- Save the event and queue the job in one transaction, then return 2xx.
- Never run steps inside the request.
- Cap bodies at 1 MB.
- Retry failed steps with backoff, then park the run for replay.

### Security

- Spring Security lets `/hooks/**` through without login or CSRF.
- Everything that changes settings needs a login, and reaches only that account's own data.
- The API may name environment variables, never return their values.

### OAuth2

- Authorization code flow with PKCE and single-use state.
- One redirect URI per app: `/oauth/callback/{app}`.
- Encrypt tokens with AES-256-GCM. The key is kept outside the database. Never log tokens or the key.
- Refresh under a per-connection lock.
- On `invalid_grant`, mark the connection "reconnect needed" and pause its runs.
- Send tokens only to that app's declared hosts.

### Connectors

- Each app is its own connector package (OAuth2 settings, webhook verification, actions).
- The core never names a specific app.

## Milestones

One per session, tests first. Large ones may take more than one. Details are in `PLAN.md`.

1. Server, database, migrations, owner login (done)
2. Webhook receiver, tested with fake signed requests (done)
3. Graph engine, worker and run history (done)
4. Data mapping and core steps (done)
5. Workflows in the database, REST API (done)
6. Visual editor (done)
7. Branching, merging, loops (done)
8. Schedule and manual triggers, templates (done)
9. Connections: OAuth2 (against a local mock provider) and API keys (done)
10. Deployment and hardening (done)
11. Wait for event (done)
12. Undo a run (done)
13. First real app: Slack (done)
14. Polling triggers (after open sign-up)
15. More apps (incoming webhooks for GitHub, Stripe, HubSpot, Instagram done)
16. Accounts (done)
17. Separate data (done)
18. Secrets per user (done)
19. Safe for strangers (done)
20. Connect with one click (GitHub App and Slack done)
21. Running it

## Out of scope for now

A step that runs user code, teams, billing, a public connector marketplace, AI steps.

## Guide

`GUIDE.md` explains the project to someone who knows nothing about it, from the logical, technical
and code points of view. After implementing anything, update it before calling the work done: the
affected sections, the current state line, and a row in its log.
