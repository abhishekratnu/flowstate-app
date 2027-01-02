# Flowstate: full plan

A small, single-user take on Zapier and n8n. Scope and order accepted; rules are in `CLAUDE.md`.

## The road from here (2027-01-02)

**Where this ends:** anyone can sign up at our own address, press **Connect** on an app, pick events,
switch a workflow on and have real events run it.

Work the stages in order. Each has what **you** do (accounts, money, forms) and what **Claude** does (code).
A stage is done only when it works with the real app: a real issue, a real message, a real test payment.
Automated tests still use stand-ins, but they no longer count as done.

**For now** an ngrok address stands in for stage A, so stage B comes next. It works only while the app and
ngrok run on this computer. Do stage A before stage E, and update the address in every registered app then.

Secrets go straight into `.env` on the server. Never paste one into a chat.

| Stage | You do | Claude does | Done when |
|---|---|---|---|
| **A. Go online** | Buy a domain. Rent one small Linux server | Commit the GitHub work, deploy with sign-up closed, set up backups | You sign in at `https://your-domain` |
| **B. GitHub** | Register the GitHub App (README), paste its four values, install it | Fix what real GitHub shows up | Opening a real issue makes a run |
| **C. Email** | Sign up with an email sending service and verify your domain with it | Configure and test sign-up and password mails | A real verification mail arrives |
| **D. Safe to share** (18, 19) | Decide the limits per user | Each user's own secrets; block `http` steps from private addresses; limits; suspend an account | The tests for 18 and 19 pass on the server |
| **E. Open sign-up** | Approve a privacy policy and terms. Ask a friend to try it | Draft those pages, open sign-up, monitoring (21) | Your friend signs up and runs a workflow on their own GitHub |
| **F. Slack** | Create a Slack app, turn on public distribution | One event address for all workspaces, event picker, connect button | A real message in a real workspace makes a run |
| **G. Stripe** | Create a Stripe account, use test mode | User pastes a restricted API key; Flowstate creates the webhook itself | A test payment makes a run |
| **H. HubSpot** | Create a developer account and app | Connect button, event picker | A new test contact makes a run |
| **I. Instagram** | Meta developer account, business verification, app review | Connect button, event picker | A real comment on your account makes a run |
| **J. More like Zapier** (14, 15) | Choose which actions and apps matter most | Ready-made actions (create issue, send mail, add contact), polling, more templates | A GitHub issue posts to Slack, built by clicking only |

Stages B and F to I each need the same three things from you: register on that app, give it our address
(`https://your-domain/...`, Claude gives the exact one), and put its ID and secrets in `.env`.
Your users then only press **Connect**. Stripe is the exception: each user pastes a key.

### What can hold this up (checked 2027-01-02, check again at each stage)

- **Slack:** public distribution is enough to try it with others, but Slack says apps distributed
  commercially belong in its Marketplace, which reviews them. Unlisted apps also have tight limits on
  reading channel history.
- **HubSpot:** an app not listed in the Marketplace can only be installed by a small number of accounts
  (reports say 25 or fewer).
- **Instagram:** using other people's accounts needs Meta's business verification and app review. This can
  be refused, and may need a registered business. Start it early.
- **Stripe:** check that a restricted key with webhook write access is enough before building.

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
| 10 | Deployment and hardening | Done |
| 11 | Wait for event | Done |
| 12 | Undo a run | Done |
| 13 | First real app, polling triggers | Next |
| 14 | More apps | Incoming webhooks for GitHub, Stripe, HubSpot, Instagram done |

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

### 11. Wait for event

- A `wait` step: a run pauses until a matching signed event arrives, or until a deadline (up to 30 days).
- Its settings: the webhook address and signing secret of the awaited event, the field to read from it,
  the value from the run it must equal, and the timeout. Exits: `received` and `timeout`. Later steps
  can read the event's data.
- The same signature, timestamp, duplicate and size rules as trigger webhooks.
- A waiting run holds no worker and survives restarts. An event that arrives shortly before the wait
  starts is not lost. Exactly one exit is taken, and a duplicate never resumes a run twice.
- The run page shows what is awaited and until when. Not inside loops in this version.

Decided: every run matching an event goes on; an event received before the deadline wins; events are
accepted while the workflow is off; "Test this step" does not wait and a test run waits at most 5
minutes; one address per wait step.

**Done when:** "send invoice, wait up to 3 days for a payment with the same `order_id`, then thank or
remind" works against a local mock server.

### 12. Undo a run

- An `http` step can have an undo request (method, URL, headers, body, connection) that may use the
  step's own response. It follows the `http` step's host, HTTPS, redirect, timeout and size rules.
- Editing a workflow doesn't change how old runs are undone. Resolved secrets and tokens are never stored.
- From a finished or parked run: a preview, then a confirmation. Undo runs in the job queue, in reverse
  order of completion, including each loop item. Emails and steps without an undo request show as
  "can't undo".
- The same undo is never knowingly sent twice. An unknown outcome is marked and asked about, not retried.
  A failure stops the undo and it can be retried.
- A record of who undid what and when, kept by the data retention rule.

Not included: bulk undo, automatic undo, undo steps inside a workflow, app-specific connectors,
detecting records edited by someone else.

Decided: failed requests are listed as "outcome unknown, can't undo"; you settle an unknown undo; a run
cannot be tried again once an undo is asked for; kept 30 days from the undo; a recreated connection is
refused.

**Done when:** a finished run's requests to a local mock server can be previewed and reversed.

### 13. First real app: Slack

- A connector package: sign-in with OAuth2 (PKCE, no client secret), request signature, the steps
  "send a message" and "add a reaction", and two templates.
- Small core changes, none naming the app: an address check before events are sent, public OAuth2
  clients, another name for the bearer token type, and telling a connection its access is over.

**Done when:** a signed Slack event starts a run that sends a message, against a local mock Slack.

### 14. Polling triggers

For apps that send no events: a saved position, so each item is processed once.

### 15. More apps

One at a time. Each should need a new package and templates, and no core changes. GitHub sends no signed
timestamp, so it can't meet the current stale-timestamp rule.

## Not included

- A code step running your own JavaScript or Python. It needs a secure sandbox; worth
  revisiting after milestone 14.
- Teams, billing, a public connector marketplace, AI steps.

## Decisions for you

| Decision | Suggestion | Needed by |
|---|---|---|
| First app | Slack (chosen) | Milestone 13 |
| How long to keep event data | 30 days | Milestone 10 |

## Open sign-up (agreed 2026-12-31)

Goal: anyone can create an account, connect their own apps and run their own workflows, seeing nothing
of anyone else's. This replaces "one user (the owner)" in `CLAUDE.md` and "Teams, billing..." stays out
of scope: an account is one person.

Sign-up stays closed until milestones 16 to 19 are all done.

| # | Milestone | What it covers |
|---|---|---|
| 16 | Accounts (done) | Users table, sign-up, email verification, password reset, sign-in limits, account deletion. The present owner becomes the first user |
| 17 | Separate data (done) | An owner on every workflow, run, event, sample, connection, OAuth state, undo and imported name. Names unique per user. Every query filtered by user, with a test that one user gets 404 for another's |
| 18 | Secrets per user (done) | Webhook signing secrets and `{{secret.NAME}}` move from `.env` to the database, encrypted. No user can name or list a server variable |
| 19 | Safe for strangers (done) | `http` steps and connections refuse private, loopback, link-local and metadata addresses, checked on the address actually connected to. Limits per user on workflows, events, runs, stored data and email; fair sharing of workers; no sending to arbitrary addresses from the server's mail account; a way to suspend an account |
| 20 | Connect with one click (GitHub done, ahead of 18 and 19) | A GitHub App first, then Slack (one event address, routed by workspace), Stripe, HubSpot, Instagram. One app per milestone session. Flowstate registers each webhook itself where the app allows |
| 21 | Running it | A server and domain in place of the tunnel, a privacy policy and terms, off-server backups, monitoring |

### What is unsafe today

- The `http` step connects to any address, including the server's own network.
- `{{secret.NAME}}` and webhook secrets read the server's variables, which would be shared by everyone.
- Nothing records who owns a workflow, run or connection.
- The `email` step sends to anyone from the server's mail account.

### Outside our control

Other people's accounts can only be connected to an app its maker has allowed to be shared. Meta asks
for business verification and app review, and others have reviews or install limits. Check each app's
current rules before its milestone 20 session, and start Meta's early.

### Decisions for you

| Decision | Suggestion | Needed by |
|---|---|---|
| Sign-in | Email and password; "Sign in with GitHub" later | Milestone 16 |
| Mail provider for verification and reset | A transactional mail service | Milestone 16 |
| `email` step for new users | Only to their own verified address | Milestone 19 |
| First one-click app | GitHub | Milestone 20 |
| Where it runs, and the domain | One small server | Milestone 21 |
| Polling triggers (14) | After open sign-up | Now |
