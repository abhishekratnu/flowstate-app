# Flowstate: full plan

A small, single-user take on Zapier and n8n. Scope and order accepted; rules are in `CLAUDE.md`.

## Finished means

- Build, test and switch on workflows in the browser by connecting steps on a canvas.
- Start them from a webhook, a schedule, polling an app, or a button.
- Branch, merge and loop, passing data between steps.
- Connect apps by OAuth2 or API key.
- Inspect every run step by step, and replay failed ones.
- Start from ready-made templates.
- Run on one server over HTTPS, backed up, without losing events on restart.

## How we work

One milestone per session: agree the plan, write tests first, implement, run the app for real,
update the README, commit. Large milestones may take more than one session.

## Milestones

| # | Milestone | Status |
|---|---|---|
| 1 | Server, database, migrations, login | Done |
| 2 | Webhook receiver | Done |
| 3 | Graph engine, worker, run history | Done |
| 4 | Data mapping and core steps | Done |
| 5 | Workflows in the database, REST API | Done |
| 6 | Visual editor | Done |
| 7 | Branching, merging, loops | Done |
| 8 | Schedule and manual triggers, templates | Done |
| 9 | Connections: OAuth2 and API keys | Done |
| 10 | Deployment and hardening | Next |
| 11 | First real app, polling triggers | |
| 12 | More apps | |

### 3. Graph engine, worker, run history

- A workflow is nodes and edges. Today's step list loads as a straight line.
- Turn the scheduler on. Each step is saved as it finishes, so a retry resumes at the failed step.
- A run keeps the workflow version it started with.
- `log` step, retry with backoff, park, replay. Run list and detail pages behind login.

**Done when:** a signed request becomes a finished run, and a failed one can be replayed.

### 4. Data mapping and core steps

- Expressions such as `{{trigger.body.email}}`: reading and simple functions, no arbitrary code.
- Steps: `log`, `set`, `filter`, `http`, `email`, `delay`.
- `http`: payload data can't choose the host, no redirects, timeouts, response size limit.
- Secrets never appear in run history.

### 5. Workflows in the database

- Create, edit, switch on and off, delete, with version history.
- YAML import of the existing file, and export.
- REST API behind login and CSRF. Validation reports which node is wrong.

### 6. Visual editor

- React with React Flow, built by Maven and served by the same app.
- Canvas, step palette, settings panel, field picker from sample data.
- Listen for a test event, test a single step, see each run on the canvas.
- The code is in the sibling folder `../flowstate-frontend`.

**Done when:** a workflow can be built, tested and switched on without touching a file.

### 7. Branching, merging, loops

- `if` and `switch`, parallel branches, merge.
- Loop over a list, with a maximum item count. No open-ended loops.
- An error path per step, and an optional workflow that runs when another fails.

### 8. Schedule and manual triggers, templates

- Cron schedules with a time zone, and a "Run now" button.
- A template gallery: pick one, fill in the blanks, switch on.

| Template | Uses |
|---|---|
| Forward and reshape a webhook | `set`, `http` |
| Chat alert by incoming webhook URL | `set`, `http` |
| Form submission to email and API | `set`, `email`, `http` |
| Route by priority | `switch`, `email`, `http` |
| Daily digest | schedule, `http`, loop, `email` |
| Uptime check | schedule, `http`, `if`, `email` |
| Delayed follow-up | `delay`, `email` |

### 9. Connections

- OAuth2 as specified in `CLAUDE.md`, tested against a mock provider.
- API keys, encrypted the same way, sent only to declared hosts.
- A connections page: connect, reconnect, delete. Paused runs resume after reconnecting.

### 10. Deployment and hardening

- Container image, Compose file, reverse proxy with HTTPS, login throttling.
- Nightly backup and a tested restore. Encryption key backed up separately.
- Health check, email on parked runs, deletion of old event data.

### 11. First real app

- A connector package: triggers, actions, forms for the editor, templates.
- Polling triggers, with a saved position so each item is processed once.
- GitHub sends no signed timestamp, so it can't meet the current stale-timestamp rule. Slack
  signs one, which fits. Confirm its PKCE support first.

### 12. More apps

One at a time. Each should need a new package and templates, and no core changes.

## Not included

- A code step running your own JavaScript or Python. It needs a secure sandbox; worth
  revisiting after milestone 12.
- Teams, billing, a public connector marketplace, AI steps.

## Decisions for you

| Decision | Suggestion | Needed by |
|---|---|---|
| First app | Slack | Milestone 11 |
| How long to keep event data | 30 days | Milestone 10 |
