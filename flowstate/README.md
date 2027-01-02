# Flowstate

A small workflow automation tool. Rules and milestones are in `CLAUDE.md`.

## Run

Needs Java 21 and Docker.

```sh
cp .env.example .env      # then fill it in
docker compose up -d
set -a; source .env; set +a
./mvnw spring-boot:run
```

Then open http://localhost:8080 and log in.

The pages come from `../flowstate-frontend`, which must sit beside this folder. Maven builds it into
the app, downloading its own copy of Node the first time. `-Dfrontend.skip=true` leaves it out.

The app listens on 127.0.0.1 only. On a server, put a reverse proxy with HTTPS in front
of it and have it send `X-Forwarded-Proto`, so the session cookie is marked `Secure`.

`FLOWSTATE_DB_PASSWORD` takes effect when the database volume is first created.

## On a server

Needs a Linux server with Docker and Compose, ports 80 and 443 open, and a domain name whose DNS
points at it. Copy both folders (`flowstate` and `flowstate-frontend`) there, then, in `flowstate`:

```sh
cp .env.example .env      # fill it in, including FLOWSTATE_DOMAIN and a new database password
docker compose -f compose.prod.yaml up -d --build
```

Open `https://your-domain`. The proxy gets the certificate by itself. Only the proxy is reachable
from outside. The production setup has its own database, separate from the one used for development.

**Keep a copy of `FLOWSTATE_ENCRYPTION_KEY` away from the server**, for example in a password
manager. It is deliberately not in the database backups, and without it saved connections cannot be
read.

To update, copy the new code over and run the same `up -d --build`. Run `./mvnw test` first: the
image is built without tests.

### Backups

A dump of the database is written to `backups/` when the stack starts and every night at 02:00 UTC,
and kept for 14 days. They are on the same disk as the database, so **copy them to another machine**.
They hold event data, so treat them as private (on Linux they belong to root).

```sh
docker compose -f compose.prod.yaml exec -T backup sh /backup.sh now   # one now
deploy/restore.sh backups/flowstate-20270101T020000Z.dump              # put one back
```

A restore loads the file beside the current database first, so a bad file changes nothing, and keeps
the replaced database as `flowstate_before_restore` until the next restore. On a new server: fill in
`.env` with the same key, start the stack, copy the dump into `backups/` and restore it. Runs that
were unfinished when the dump was made carry on after a restore, so a step may happen a second time.

### Looking after itself

- **Sign-in:** five attempts without success block that address for 15 minutes. Restarting forgets.
- **Health:** `GET /actuator/health` needs no login and says only `UP` or `DOWN`. Point an uptime
  monitor at it.
- **Parked runs:** set `FLOWSTATE_ALERT_EMAIL` and the SMTP settings to be emailed. The message names
  the workflow and step and links to the run; it carries no event data.
- **Old data:** events and their runs are deleted 30 days after the run ended (`FLOWSTATE_RETENTION`).
  An undone run is kept 30 days from the undo, and one with an unfinished undo is kept until it is finished.
  Unfinished runs are kept. An event deleted this way would be accepted again if re-sent, but its old
  signature time is refused.

## Accounts

The owner, set in `.env`, always signs in. Others can have accounts only if `FLOWSTATE_SIGNUP_OPEN=true`,
which needs the `FLOWSTATE_SMTP_*` settings and `FLOWSTATE_PUBLIC_URL`.

Before opening it, set `FLOWSTATE_OPERATOR_NAME` and `FLOWSTATE_CONTACT_EMAIL`, which everyone can see, and
read `/terms` and `/privacy`. They are drafts that describe what the code does, not legal advice. Signing up
needs a tick to agree to them.

Each account sees only its own workflows, runs, connections and secrets. Anyone but the owner:

- saves their own secrets under **Connections**, and cannot use the server's variables;
- cannot reach private addresses (this server, its network) with an `http` step;
- can email only their own sign-in address;
- has limits on workflows, runs and emails a day, stored data, secrets and workers. Change them with
  `FLOWSTATE_LIMITS_WORKFLOWS`, `_EVENTSPERDAY`, `_STORAGEBYTES`, `_EMAILSPERDAY`, `_SECRETS`, `_RUNSATONCE`.

The owner can suspend or restore an account on the **Account** page.

Names of workflows and connections need only be unique within an account. Deleting an account removes its
data. The workflows file and `FLOWSTATE_ALERT_EMAIL` are the owner's alone.

- **Signing up** asks only for an email address. The link sent there, good once and for an hour, is where the
  password (12 characters or more) is chosen. A forgotten password works the same way, at `/forgot`.
- A new password ends that account's sessions. **Account**, in the top bar, deletes it.
- The owner's password is changed in `.env`, not by email.

## Workflows

Workflows are stored in the database and built in the browser:

1. **New workflow.** Give it a name and choose its signing secret: a variable in `.env` whose name ends
   in `_WEBHOOK_SECRET`. The Webhook step shows the address to send events to.
2. **Listen for an event**, then trigger one in the other system. It is kept as the sample, even while
   the workflow is off. Or type a sample in.
3. **Add steps** by clicking or dragging them. Drag from the dot under a step to the dot above another to
   connect them; select a connection and press Delete to remove it.
4. **Fill in a step.** Click into a setting, then click a name under "Data you can use" to insert it.
5. **Test this step**, or **Test run** for all of them. Both are real: requests are made and email is sent.
6. **Switch it on.**

A workflow that is off can be saved unfinished. One that is on is only saved without problems.

To start from a file instead, copy `workflows.example.yaml` to `workflows.yaml`, set its `hook-id`, and set
`FLOWSTATE_WORKFLOWS_FILE` and the workflow's secret in `.env`. At startup each workflow in the file
is imported **once**, switched on. Later edits to the file are ignored: send it to
`/api/workflows/import` to apply them.

## Schedules and Run now

The first step of a workflow says what **starts** it:

| Starts | When |
|---|---|
| Webhook | An event arrives at its address |
| Schedule | At the times given, while the workflow is on |
| Manual | You press **Run now** |

A schedule has five fields (minute, hour, day of month, month, day of week) and a time zone:
`0 9 * * *` is daily at 09:00, `*/15 * * * *` every 15 minutes, `0 9 * * MON-FRI` on weekdays. If both
the day of month and the day of week are given, **both** must match. A time that the clocks skip in
spring is moved on. Times missed while the app was down give one run when it is back.

**Run now** starts a scheduled or manual workflow at once, even if it is off. Steps of these two see
`{{trigger.body.firedAt}}`, `date`, `weekday` and `timeZone` instead of an event.

In a YAML file, a webhook needs no `trigger`; the others have no `connector` or `secret-env`:

```yaml
trigger: {type: schedule, cron: '0 9 * * *', time-zone: Europe/London}
```

## Templates

**Templates** has ready-made workflows: forward and reshape a webhook, chat alert, form submission,
route by priority, daily digest, uptime check and delayed follow-up. Pick one, fill in the blanks,
check it in the editor and switch it on. Those that send email need the SMTP settings below.

The uptime check retries a failing address like any step, so its email comes a little over an hour
after the check, and each check that fails sends its own.

Two more are for Slack: reply to a mention, and forward channel messages.

A template is a file in `src/main/resources/templates`, with blanks written `[[name]]`.

## Connections

**Connections** holds your access to other apps, so that an `http` step can use it: choose one under
**Connection** in the step (`connection: <name>` in YAML). Set `FLOWSTATE_ENCRYPTION_KEY` first
(see `.env.example`); keys and tokens are stored encrypted with it.

| Kind | How |
|---|---|
| API key | Paste the key and say which hosts it may be sent to, and in which header |
| OAuth2 | Sign in at the app and allow access. Slack is the one real app so far |

- A connection is only ever sent to its own hosts, over https (or within this machine). A step with
  another host is refused.
- An OAuth2 token is renewed by itself. If the app has withdrawn access, the connection shows **reconnect
  needed** and runs that reach it **pause**, without using up attempts. After **Reconnect** they go on by
  themselves.
- An API key that is refused fails the step like any other error. Use **Replace key**, then replay the run.
- Deleting a connection makes the steps that use it fail, paused ones included.
- An app that you sign in to needs `FLOWSTATE_OAUTH_<APP>_CLIENT_ID` and, unless it is a public client such
  as Slack, `_CLIENT_SECRET`. It must know the address `/oauth/callback/<app>` of this server.

To see OAuth2 at work, `./mvnw spring-boot:test-run` starts the app with a mock provider and a throwaway
database at http://localhost:8090. The login is in `src/test/java/com/example/flowstate/IntegrationTest.java`.

## Slack

Flowstate needs a public https address (`FLOWSTATE_PUBLIC_URL`). The server's owner registers one Slack app;
each user then presses **Connect Slack**.

1. At https://api.slack.com/apps create an app, just for Flowstate: switching on PKCE cannot be undone
   without Slack's support.
2. Under **OAuth & Permissions** switch on **PKCE**, leave token rotation off, add the redirect URL
   `<public address>/oauth/callback/slack`, and add the bot scopes `chat:write`, `reactions:write`,
   `reactions:read`, `app_mentions:read`, `channels:history` and `users:read`.
3. In `.env` set `FLOWSTATE_OAUTH_SLACK_CLIENT_ID` and `SLACK_WEBHOOK_SECRET` (the app's signing secret),
   then restart.
4. Under **Event Subscriptions** switch events on, set the request URL to `<public address>/hooks/app/slack`,
   and subscribe to the bot events `app_mention`, `message.channels`, `reaction_added` and `app_uninstalled`.
5. So that other workspaces can install it, switch on **Manage Distribution → Public Distribution**.
6. Under **Connections**, press **Connect Slack**, then invite the bot to a channel with `/invite @name`.
7. In a workflow, set **Starts** to **App event**, choose Slack and the events, and switch it on.

Anyone can connect Slack to send messages. Only an **admin of the workspace** also gets its events, because
they show what the bot sees. What the bot itself does, edits, and private conversations start nothing. A
connection made before these scopes has to be reconnected.

The owner can still start one workflow from its own address instead, as the Slack templates do: choose the
`slack` connector and `SLACK_WEBHOOK_SECRET` and use that address as the request URL. A message can be sent
twice if the server stops between sending and saving. Sent messages cannot be undone.

## GitHub, Stripe, HubSpot, Instagram

Each is a sender to choose under a workflow's Webhook step, with a template that posts to Slack. Put its
secret in `.env`, restart, make the workflow, switch it on and give the app the workflow's public address.
To call these apps back, use an API key connection in an `http` step.

| App | Secret in `.env` | Where to give the address |
|---|---|---|
| GitHub | `GITHUB_WEBHOOK_SECRET`, your own | Repository **Settings → Webhooks**; content type `application/json`; paste the same secret |
| Stripe | `STRIPE_WEBHOOK_SECRET`, the endpoint's `whsec_…` | **Developers → Webhooks**, add an endpoint, pick events |
| HubSpot | `HUBSPOT_WEBHOOK_SECRET`, the app's client secret | A developer-platform app with the webhooks feature (`hs project create`), `targetUrl` |
| Instagram | `INSTAGRAM_WEBHOOK_SECRET`, the Meta app secret; and `FLOWSTATE_INSTAGRAM_VERIFY_TOKEN`, your own | Meta App Dashboard, the callback URL and verify token |

- **GitHub and Instagram sign no timestamp.** An event is known by its signature, so a request sent again
  runs nothing. That lasts as long as the event is kept (`FLOWSTATE_RETENTION`); after that a captured
  request would be accepted again. A redelivery from GitHub is ignored too: use replay here instead.
- **GitHub's event name** is in a header that workflows cannot read. Filter on the body.
- **HubSpot** sends a list of events in one request: loop over `{{trigger.body}}`. Its signature covers the
  address, so `FLOWSTATE_PUBLIC_URL` must be exactly the one HubSpot sends to.
- **Instagram** needs a business or creator account, a published (Live) Meta app, and the account
  subscribed to it: `POST https://graph.instagram.com/<version>/<account id>/subscribed_apps`. Comments
  also need Meta's Advanced Access.

## GitHub App

With this, each user connects their own GitHub and gets all its events, with no webhook or secret to set up.
(The repository webhook above still works.)

1. Register an app at https://github.com/settings/apps/new:

   | Field | Value |
   |---|---|
   | Homepage URL | anything, such as your public address |
   | Callback URL | `<address you open Flowstate at>/oauth/callback/github`, such as `http://localhost:8080/oauth/callback/github` |
   | Setup URL | the same, with **Redirect on update** ticked |
   | Request user authorization (OAuth) during installation | off |
   | Webhook URL | `<public https address>/hooks/app/github` |
   | Webhook secret | a long random text of your own |
   | Repository permissions | **Read-only** for what you want events from: Contents, Issues, Pull requests and so on |
   | Organization permissions | Members: **Read-only**, if organisations should be connectable |
   | Subscribe to events | tick the ones you want. Only ticked events are ever sent |
   | Where can it be installed | **Any account**, if others will use it |

2. Create a client secret on the app's page, set the four `FLOWSTATE_GITHUB_APP_*` variables in `.env`, and
   restart.
3. Under **Connections**, press **Connect GitHub**, install the app and choose **All repositories** to include
   ones you create later.
4. In a workflow, set **Starts** to **App event**, choose the events and switch it on.

GitHub must be able to reach the webhook URL, so on your own computer you need a tunnel to it. The callback
can stay on `localhost`. A personal account, or an organisation you are an admin of, can be connected.
Steps read the event as `{{trigger.body...}}` and its kind, such as `issues`, as `{{trigger.event}}`.

## API

| Request | Does |
|---|---|
| `GET /api/workflows` | Lists them |
| `POST /api/workflows` | Creates one, switched off, with a random hook address |
| `GET`, `PUT`, `DELETE /api/workflows/{id}` | Reads, saves a new version, deletes |
| `POST /api/workflows/{id}/enable`, `/disable` | Switches it on or off |
| `GET /api/workflows/{id}/versions`, `/versions/{n}` | History |
| `GET /api/workflows/{id}/export`, `/api/workflows/export` | YAML |
| `POST /api/workflows/import` | YAML in: new names are created (off unless the file says `enabled: true`), known names get a new version |
| `GET /api/catalog` | Kinds of step with their settings, and the names (never the values) of usable secrets |
| `GET`, `PUT /api/workflows/{id}/sample` | The sample event; `PUT` it as `text/plain` |
| `POST`, `DELETE /api/workflows/{id}/listen` | Waits up to 5 minutes for the next event and keeps it as the sample; stops waiting |
| `POST /api/test-step` | Carries out one step of a draft, for real, without saving anything |
| `POST /api/workflows/{id}/test-run` | Runs the saved workflow on the sample, even if it is off |
| `POST /api/workflows/{id}/run` | Run now, for a scheduled or manual workflow |
| `GET /api/templates`, `POST /api/templates/{id}` | Lists templates; creates a workflow from `{"name", "connector", "secretEnv", "values"}` |
| `GET /api/connections` | Apps that can be connected, and connections (never their keys or tokens) |
| `POST /api/connections` | Stores an API key: `{"app": "generic", "name", "key", "hosts", "header", "prefix"}` |
| `PUT /api/connections/{id}/key` | Replaces the key: `{"key"}` |
| `POST /api/connections/authorize` | Starts signing in, with `{"app", "name"}` or `{"id"}` to reconnect; gives the `url` to open |
| `DELETE /api/connections/{id}` | Deletes it |
| `GET /api/runs`, `/api/runs?workflowId=`, `/api/runs/{id}` | Run history |
| `POST /api/runs/{id}/replay` | Continues a parked run |
| `GET /api/runs/{id}/undo` | What undoing the run would send, or how far it has got. Sends nothing |
| `POST /api/runs/{id}/undo` | Confirms the undo |
| `POST /api/runs/{id}/undo/actions/{action}` | `{"decision": "send-again"}` or `{"decision": "done"}` for one that failed or is unknown |
| `GET /api/csrf` | The token every change must send |

A workflow to create:

```json
{"name": "greet", "connector": "generic", "secretEnv": "EXAMPLE_WEBHOOK_SECRET",
 "nodes": [
   {"id": "hello", "type": "set", "config": {"text": "hi {{trigger.body.name}}"}, "position": {"x": 0, "y": 0}},
   {"id": "say", "type": "log", "config": {"message": "{{steps.hello.text}}"}}],
 "edges": [{"from": "hello", "to": "say"}]}
```

`PUT` takes the same plus `version`, the one you started from; if someone saved since, you get 409.
To go back, read an old version and `PUT` it. While a workflow is off, a save succeeds and `problems`
lists what is still wrong, each with the node it is in. While it is on, a save with any problem is
refused with 400, as is switching on or testing one. A graph that makes no sense, such as a circle, is
always refused. An unauthenticated call gets 401. Send JSON as `application/json` and YAML as `application/yaml`;
anything else gets 415.

With `curl`, log in once, then send the token with each change:

```bash
set -a; source .env; set +a
B=http://127.0.0.1:8080; J=$(mktemp)
read -rs -p 'Password: ' PW; echo
T=$(curl -s -c $J -b $J $B/login | sed -n 's/.*name="_csrf" type="hidden" value="\([^"]*\)".*/\1/p')
curl -s -c $J -b $J $B/login --data-urlencode "username=$FLOWSTATE_OWNER_USERNAME" --data-urlencode "password=$PW" --data-urlencode "_csrf=$T"
TOKEN=$(curl -s -c $J -b $J $B/api/csrf | sed 's/.*"token":"\([^"]*\)".*/\1/')
curl -s -b $J $B/api/workflows
curl -s -b $J -H "X-CSRF-TOKEN: $TOKEN" -H "Content-Type: application/yaml" $B/api/workflows/import --data-binary @workflows.yaml
```

Deleting a workflow keeps its run history, and runs already queued still finish.

## Webhooks

Send events to `POST /hooks/{hook-id}`. The `generic` connector expects
[Standard Webhooks](https://www.standardwebhooks.com) headers: `webhook-id`, `webhook-timestamp`
and `webhook-signature`.

| Response | Meaning |
|---|---|
| 202 | Stored and queued, or this event ID was already received |
| 401 | Bad signature, or timestamp more than 5 minutes off |
| 404 | Unknown hook ID, or the workflow is switched off and not listening for a test event |
| 413 | Body over 1 MB |
| 503 | The server lacks the workflow's secret |

## Steps

A step has a `type`, settings under `with`, and optionally an `id` for later steps to refer to it
(otherwise `step1`, `step2`, …). Steps run in the order written.

| Type | Settings | Does |
|---|---|---|
| `log` | `message` (optional) | Writes a line to the application log |
| `set` | any names and values | Outputs them |
| `filter` | `when` | Ends the run successfully, without the later steps, unless `when` is true |
| `http` | `url`, `method`, `connection`, `headers`, `body` | Calls a web address and outputs `status` and `body` |
| `email` | `to`, `subject`, `body` | Sends a plain-text email |
| `delay` | `for` (`30s`, `10m`, `2h`, `1d`; up to 30 days) | Waits without holding a worker |
| `if` | `when` | Leaves by `true` or `false` |
| `switch` | `value`, `cases` (up to 20) | Leaves by the matching case, or `default` |
| `loop` | `over`, `limit` (100, at most 1000) | Runs the steps on `each` once per item, then goes on |
| `merge` | none | Outputs the results of the branches that reached it |
| `wait` | `secret-env`, `match`, `equals`, `timeout` | Waits for a matching event, then leaves by `received` or `timeout` |

`http`: the scheme, host and port of `url` must be written out, so event data can't choose where a
request goes. Redirects aren't followed. Anything but a 2xx answer fails the step and is retried.
The whole exchange has 30 seconds, and the answer is capped at 1 MB. `method` defaults to `POST`
with a body and `GET` without.

`email` needs the `FLOWSTATE_SMTP_*` and `FLOWSTATE_MAIL_FROM` settings in `.env.example`.
STARTTLS is required unless `FLOWSTATE_SMTP_STARTTLS=false`.

## Waiting for an event

A **Wait for event** step pauses a run until a matching event arrives, or until a deadline. For
example: send an invoice, wait up to 3 days for a payment with the same `order_id`, then send thanks
or a reminder.

| Setting | Meaning |
|---|---|
| `secret-env` | The secret ending `_WEBHOOK_SECRET` that the sender signs with |
| `match` | The field to read in the event: `order_id`, `data.order.id`, `items.0.id` |
| `equals` | The value from this run it must be, such as `{{trigger.body.order_id}}` |
| `timeout` | `30m`, `2h`, `3d`; up to 30 days |

Each wait step has its own address, `/hooks/{id}`, shown in the editor after the first save. It stays
the same across versions, and is exported as `address`. Events sent there follow the same rules as
trigger webhooks (see below). They are accepted while the workflow is off, and for a deleted workflow
as long as a run is still waiting.

- Later steps read the event as `{{steps.<id>.body.…}}`.
- An event that arrived after the run started, but before it reached the wait, counts.
- **Every run that matches goes on**, if several wait for the same value.
- An event received before the deadline wins, even if it is handled after it.
- A waiting run takes no worker and survives restarts.
- **Test this step** does not wait: it tries a sample you type, or the last event sent to the address.
  A **test run** does wait, for at most 5 minutes.
- Not inside loops.

## Branches, loops and failures

In the editor, arrows leave from a step's named exits. In a YAML file an edge names one with `port`:

```yaml
edges:
  - {from: check, to: thank, port: 'true'}
  - {from: check, to: remind, port: 'false'}
```

- **Branches** run independently: one that is waiting or being retried doesn't hold up the others.
  A step with several arrows into it runs once they are all over, if at least one reached it. Reading
  the result of a step on a branch that wasn't taken fails, unless wrapped in `default` or `exists`.
- **Loops** work on one item at a time. Steps inside read `{{loop.item}}` and `{{loop.index}}`; steps
  after it read `{{steps.NAME.results}}`, one entry per item. A list longer than the limit fails the
  step rather than being cut. Loops can't be nested, and nothing outside a loop can lead into it.
- **Error path:** every step has an `error` exit (the dot on its right). It is taken after the last
  retry, the run goes on, and `{{steps.NAME.error}}` says what went wrong. Without one the run is
  parked, after the other branches have finished.
- **Failure workflow:** choose one under the Webhook step (`on-failure: <name>` in YAML). When a run is
  parked it starts with the event `{"workflow", "runId", "errors": [{"step", "message"}]}`. It must be
  switched on. A failure workflow's own failure starts nothing.

## Expressions

| Write | To get |
|---|---|
| `{{trigger.body.email}}` | A field of the event. A body that isn't JSON is one text, `{{trigger.body}}` |
| `{{trigger.body.items[0].name}}`, `{{trigger.body['odd key']}}` | List items and unusual names |
| `{{steps.order.customer}}` | The output of an earlier step |
| `{{secret.NAME}}` | Your saved secret `NAME` (for the owner also `FLOWSTATE_SECRET_NAME`), in `http` steps only |

A value that is exactly one expression keeps its type; inside other text it becomes text. Reading a
field that isn't there fails the step, unless wrapped in `default` or `exists`.

Functions: `upper`, `lower`, `trim`, `length`, `json`, `join(list, separator)`,
`lines(list, 'field')` (that field of each item, one per line),
`default(value, fallback)`, `exists`, `equals`, `greaterThan`, `lessThan`, `contains`, `not`,
`and`, `or`. They can be nested. Nothing else runs.

Secrets are replaced with `[secret]` in everything an `http` step records.

## Runs

Each accepted event, scheduled time or Run now becomes a run, usually starting within a second.
See the runs at http://localhost:8080/runs. Opening one shows it on the canvas; click a step for its result.

- A run keeps the steps it was created with, even if the workflow changes later.
- Each step is saved as it finishes. A failed step is retried after 30 seconds, 2 minutes,
  10 minutes and 1 hour (`flowstate.retry-delays`), then the run is parked.
- **Try again from the failed step** on a parked run gives the failed step a fresh set of attempts. Finished steps don't
  run again.
- If the app stops during a step, that step runs again, so a step can happen more than once.
  It can take several minutes for the interrupted job to be picked up.

## Undoing a run

Give an **http** step an **Undo request**: a method, URL and, if needed, headers, body and connection.
It can read the step's own answer as `{{output.body.…}}`, and follows the same host, HTTPS, redirect,
timeout and size rules as the request itself.

```yaml
- id: invoice
  type: http
  with:
    url: https://api.example.com/invoices
    body: {order: "{{trigger.body.order_id}}"}
    undo:
      method: DELETE
      url: https://api.example.com/invoices/{{output.body.id}}
      connection: books
```

On a finished or parked run, **Undo…** lists what would be sent, newest first, including each loop
item. Nothing is sent until you confirm.

- **Can't undo:** emails, http steps with no undo request, steps that failed (whether they acted is
  unknown), a value that is missing, empty or was hidden from the history, and a connection that was
  removed or recreated since.
- **A refusal stops the undo** (a 4xx answer, or the request never left). Try it again, or mark it as
  done by hand.
- **An unknown outcome is never retried by itself:** a timeout, a server error, or the app stopping
  mid-request. Look in the other system, then choose **It happened** or **Send again**. After a crash
  it can take about half an hour to show as unknown.
- Editing the workflow does not change how old runs are undone.
- Once an undo is asked for, the run can't be tried again.
- Secrets are read when a request is sent and are never saved. Who did what, and when, is kept with
  the run.

## Test

```sh
./mvnw test               # both parts; needs Docker running
```

To work on the pages, start the app, then in `../flowstate-frontend` run `npm ci` once and `npm run dev`.
Open http://localhost:5173: changes show at once. `npm test` runs only the frontend tests.
