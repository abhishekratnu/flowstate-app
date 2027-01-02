# Flowstate guide

How this project works, explained for someone who knows nothing about it: the logic, the
technology and the code. It is updated after every implementation (see the log at the end).

Current state: **milestones 1 to 13 and 16 to 19 are built, and the GitHub and Slack parts of 20,** plus incoming webhooks for GitHub, Stripe, HubSpot and
Instagram. 434 server tests and 74 editor tests passed on 2027-01-02.
GitHub events and email have been tried against the real services; the other apps have not.

---

## 1. The idea

Flowstate is an automation tool: **"when something happens, do these things."** For example:
*when an order comes in, send an email, then notify a chat.*

| Word | Meaning |
|---|---|
| **Trigger** | The "when something happens" |
| **Step** | One thing to do |
| **Workflow** | A trigger plus its steps |
| **Event** | One occurrence of the trigger, such as one particular order |
| **Run** | One execution of the workflow for one event |
| **Webhook** | Another system telling you something happened, by sending a message to a web address of yours |

The central problem is **not losing work and not doing it twice**, while strangers on the
internet can reach your address. Most of the design follows from that.

Think of a post office counter. The clerk checks your parcel, stamps it, puts it on a shelf and
gives you a receipt. Delivery happens later, by someone else.

```
Sender ──► Receiver ──► Database ──► Worker ──► Steps
           (check)      (store +     (picks up
              │          queue)       the job)
              └──► replies "202 got it" immediately
```

---

## 2. The building blocks

| Tool | What it is | Why it is used |
|---|---|---|
| **Java 21** | The programming language | The chosen language |
| **Spring Boot** | A framework that supplies the web server, security and wiring | So we write only our own logic |
| **Maven** (`./mvnw`) | Downloads libraries, compiles, runs tests | [pom.xml](pom.xml) is its shopping list |
| **Postgres** | The database | Everything that must survive a restart |
| **Flyway** | Applies database changes in order | Every copy of the database ends up identical |
| **db-scheduler** | A job queue stored in Postgres | No second system to run |
| **React** | Builds web pages out of components, in the browser | The editor and the other pages |
| **React Flow** | A canvas of boxes and arrows for React | So we don't write dragging and zooming ourselves |
| **TypeScript** | JavaScript with types | Mistakes such as a misspelled field are caught before running |
| **Vite**, **Vitest** | Turns the browser code into files to serve; runs its tests | The usual pair for React |
| **SMTP** (Spring Mail) | The protocol for handing email to a mail server | The `email` step |
| **Spring Security OAuth2 client** | Speaks the OAuth2 protocol | A mistake in it would be a security hole |
| **Docker** | Runs software in isolated containers | Runs Postgres without installing it |
| **Testcontainers** | Starts a throwaway Postgres for tests | Tests use a real database |

Three Spring ideas that appear throughout the code:

- A **bean** is an object Spring creates and manages.
- **Annotations** such as `@Service` or `@Component` tell Spring "create one of these".
- **Injection:** a class lists what it needs in its constructor, and Spring passes it in.

### Where things live

There are two folders side by side: `flowstate` (the server, this one) and `flowstate-frontend` (the
pages). All Java code is under `src/main/java/com/example/flowstate/`.

| Folder | Contains |
|---|---|
| `security/` | Login and access rules |
| `webhook/` | Receiving and storing events |
| `connector/` | The contract every app plug-in follows |
| `connectors/` | The plug-ins, one folder per app |
| `connection/` | Access to accounts at other apps: encryption, OAuth2, renewal |
| `workflow/` | Stored workflows, triggers, templates, validation, YAML, and the step graph |
| `schedule/` | Starting workflows when their time comes |
| `api/` | The REST API, and the address of each page |
| `expression/` | The `{{...}}` language |
| `engine/` | The worker, retries and replay |
| `engine/steps/` | One class per kind of step |

In `flowstate-frontend/src/`:

| Folder | Contains |
|---|---|
| `pages/` | One file per page: workflow list, editor, run list, one run |
| `components/` | Parts of pages: the canvas, the settings panels, the data tree |
| `lib/` | Logic without any display: calls to the server, graph rules, expressions |

---

## 3. Milestone 1: the foundation and login

**Logic:** before receiving anything, the app needs to start, have a database, and keep
strangers out.

### Database

[compose.yaml](compose.yaml) tells Docker to run Postgres. At startup, Flyway runs the SQL files
in `src/main/resources/db/migration` in number order and records which ones it has run. `V1`
creates the job queue's table. An applied file is never edited; a new one is added.

### Passwords

The password is never stored. What is stored is a **bcrypt hash**, a one-way scramble. At login,
Spring hashes what was typed and compares.

[OwnerConfig.java](src/main/java/com/example/flowstate/security/OwnerConfig.java) reads the
username and hash from **environment variables** (settings given to a program from outside, so
secrets stay out of the code). If either is missing or malformed, the app refuses to start. The
error never repeats the value.

### Security rules

[SecurityConfig.java](src/main/java/com/example/flowstate/security/SecurityConfig.java) denies by
default:

```java
.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()  // errors keep their real status
.requestMatchers("/hooks/**").permitAll()                  // webhooks: no login
.anyRequest().authenticated())                             // everything else: login
.csrf(csrf -> csrf.ignoringRequestMatchers("/hooks/**"))
```

**CSRF** is an attack where another website makes your logged-in browser send a request to your
app. The defence is a secret token that only your own pages contain. Webhooks come from servers,
not browsers, so they can't have that token and don't need it. They prove identity with a
signature instead.

The app listens only on `127.0.0.1` (the same machine). A public server needs an HTTPS proxy in
front.

---

## 4. Milestone 2: receiving webhooks

**Logic:** the hook address is public, so anyone can send to it. The app must answer: *is this
really from my sender, is it recent, and have I seen it before?*

### Signatures

You and the sender share a secret. The sender runs the message and the secret through
**HMAC-SHA256**, producing a fingerprint that can't be made without the secret. The app computes
it too and compares.

| Header | Purpose |
|---|---|
| `webhook-id` | Unique event number |
| `webhook-timestamp` | When it was sent |
| `webhook-signature` | Fingerprint of `id.timestamp.body` |

This format is a public specification called **Standard Webhooks**, implemented in
[StandardWebhooksVerifier.java](src/main/java/com/example/flowstate/connectors/generic/StandardWebhooksVerifier.java).

| Attack | Defence |
|---|---|
| Forge a message | No secret, so no valid signature |
| Change the body | The fingerprint no longer matches |
| Resend a captured message later | Timestamps more than 5 minutes off are refused |
| Resend it quickly with a new ID | The ID is part of what is signed |
| Guess the signature by timing the replies | `MessageDigest.isEqual` takes the same time wherever the mismatch is |
| Send a huge body to exhaust memory | Reading stops just past 1 MB |

### The receiver, in order

[WebhookController.java](src/main/java/com/example/flowstate/webhook/WebhookController.java):

1. Is this hook ID known? If not, **404**.
2. Is the body over 1 MB? **413**.
3. Is the signature valid and fresh? If not, **401**.
4. Store and queue, then **202** ("accepted").

It verifies the **raw bytes** before anything parses them, because reformatting even one space
would change the fingerprint.

### The transaction

A **transaction** makes several database writes succeed or fail together. Without one:

- event saved, app crashes, job never queued: the work is silently lost;
- job queued, event not saved: a job pointing at nothing.

`@Transactional` on
[EventIntake.java](src/main/java/com/example/flowstate/webhook/EventIntake.java) prevents both.

**Duplicates:** senders retry when unsure you received something. The database has a
`unique (workflow, event_id)` rule, and the insert says `on conflict do nothing`. A repeat gets a
202 and creates nothing.

### Workflows and connectors

At this milestone a workflow was written in a YAML file (milestone 5 moved them into the
database)
([workflows.example.yaml](workflows.example.yaml)).
The app reads it at startup and stops on any mistake, so problems show up immediately rather
than when an event arrives.

A **connector** is the plug-in for one app. The core only knows the
[Connector](src/main/java/com/example/flowstate/connector/Connector.java) interface (a contract:
"you must be able to verify webhooks"). Adding an app means adding a package, not editing the
core. Today there is one, `generic`.

---

## 5. Milestone 3: running workflows

**Logic:** events were waiting in the queue. Something has to carry them out, survive failures
and show what happened.

### The graph

A workflow is stored as **nodes** (steps) and **edges** (arrows), which branching will need
later. [Graph.java](src/main/java/com/example/flowstate/workflow/Graph.java) refuses cycles and
unknown arrows, and works out an order where each step comes after those feeding it. For now the
file's list becomes a straight line: `step1 → step2 → step3`.

### Two new tables (`V3`)

- `run`: one per event, with a **copy of the graph**. Editing the file doesn't change a run
  already created.
- `run_step`: one per started step, with status, attempts, output and error.

The receiver saves **event, run and job** in one transaction.

### The engine

The worker checks the queue every second and hands each job to
[Engine.java](src/main/java/com/example/flowstate/engine/Engine.java). Simplified:

```java
for (var node : run.graph().inOrder()) {
    if (succeeded.contains(node.id())) continue;   // don't redo finished work
    var attempt = runs.startStep(run.id(), node);  // count BEFORE running
    try {
        runs.stepSucceeded(..., run(node, context));
    } catch (Exception e) {
        runs.stepFailed(...);
        // retry later, or give up and "park"
    }
}
```

- **Backoff:** waits grow between attempts (30 s, 2 min, 10 min, 1 h), giving a broken service
  time to recover. That makes five attempts.
- **Parked:** after the last failure the run waits for you.
- **Replay:** resets the attempts and continues from the failed step
  ([Replay.java](src/main/java/com/example/flowstate/engine/Replay.java)).
- **Counting first:** if a step crashes the whole app each time, the count still rises, so it
  can't loop forever.

```
queued ─► running ─► succeeded
             │ ▲
             ▼ │
          retrying ─► parked ─► (replay) ─► queued
```

**A limit to understand:** if the app stops after a step did its work but before saving that
fact, the step runs again. Steps happen **at least once**, not exactly once. This matters once
steps send emails.

### Steps and pages

This milestone's only step was `log`, which proved the machinery worked. Milestone 4 added the
useful ones.

This milestone also had two simple pages, `/runs` and `/runs/{id}`, behind the login. Milestone 6
replaced them with ones that draw the run on the canvas.

---

## 6. Milestone 4: moving data and doing things

**Logic:** a run could happen, but the steps couldn't use what the event said, and could do
nothing outside the app. Two things were needed: a way to *point at* data, and steps that *act*.

### Expressions

A step's settings are text with blanks to fill in:

```yaml
- id: order
  type: set
  with:
    customer: "{{upper(trigger.body.name)}}"
- type: email
  with:
    to: owner@example.com
    subject: "Order from {{steps.order.customer}}"
    body: "Thanks"
```

`trigger.body.name` is a **path**: start at the event, open `body`, take `name`.
`steps.order.customer` reads what an earlier step produced. That is how data flows along.

Why write our own small language instead of letting people write code? Code can do anything,
including reading files or looping forever.
[Template.java](src/main/java/com/example/flowstate/expression/Template.java) understands only
paths, literal values and a fixed list of functions. It works in two stages:

1. **Parse:** turn the text into a small tree (`upper` → path `trigger.body.name`). Anything
   unknown is rejected here, when the app starts.
2. **Evaluate:** walk the tree against the data of one run.

Only the workflow's text is ever parsed. If an event *contains* `{{secret.X}}`, it is just those
characters. This prevents **injection**: data being mistaken for instructions.

A missing field is an error, not an empty string, so a typo can't silently send blank emails.

### What a step is now

Every step implements [Step.java](src/main/java/com/example/flowstate/engine/Step.java):

| Method | Question it answers |
|---|---|
| `type()` | What is my name in the file? |
| `info()` | What form should the editor show for me? (added in milestone 6) |
| `validate(settings)` | Are these settings sensible? Asked at startup |
| `run(context)` | Do the work |

`run` returns a [StepResult](src/main/java/com/example/flowstate/engine/StepResult.java): the
output, plus optionally "stop here" or "wait this long". Adding a kind of step means adding one
class; the engine doesn't change.

| Step | What it does |
|---|---|
| `log` | Writes a line to the app log |
| `set` | Builds new data from old |
| `filter` | Carries on only if a condition is true |
| `http` | Calls another system's web address |
| `email` | Sends a message through a mail server |
| `delay` | Pauses the run |

### Waiting without blocking

The simple way to delay 10 minutes is to make a thread sleep. A **thread** is one of a limited
number of workers, and a sleeping one does nothing else; a restart would also forget it.

Instead the engine saves "this step is waiting until 14:10" in `run_step` (`V4` adds the columns),
and reschedules the job for then. Nothing is held in memory.

A filter that says no is saved too (`stops`), so a crash just afterwards can't let the later steps
run by mistake.

### Calling other systems safely

[HttpStep.java](src/main/java/com/example/flowstate/engine/steps/HttpStep.java) sends requests to
addresses, using data from strangers. The risk is **SSRF**: an attacker making your server call
somewhere they choose, such as a private machine only your server can reach.

| Risk | Defence |
|---|---|
| Event data picks the server | Scheme, host and port must be typed literally in the workflow |
| Data adds `/` or `?` to reach another page | Values put into the URL are **percent-encoded** (`/` becomes `%2F`) |
| Data uses `..` to climb up the path | Refused |
| The server answers "go over there instead" | Redirects are not followed |
| The server never finishes answering | 30 second limit on the whole exchange |
| The server sends gigabytes | Reading stops at 1 MB |

### Secrets

An API usually wants a password-like **token**. Writing it in the workflow file would spread it
around, so the file says `{{secret.CRM}}` and the value is the secret called `CRM` that the workflow's owner saved (milestone 18).
For the server's owner it may also come from the environment variable `FLOWSTATE_SECRET_CRM`. The prefix
means a workflow can't read other variables, such as the database password.

Secrets work only in `http`, because other steps would store or email them. Whatever that step
records is **redacted**: the value is replaced by `[secret]`, even if the other server echoes it
back. The match is exact, so a server that returns it transformed (say, base64) would not be caught.

### Email

[EmailStep.java](src/main/java/com/example/flowstate/engine/steps/EmailStep.java) refuses line
breaks in the recipient and subject. Email headers are separated by line breaks, so otherwise data
could add a hidden recipient. The workflow *can* take the recipient from the event; if it does,
whoever can send events chooses who gets mail.

Because steps run **at least once**, a crash at the wrong moment can send an email or an API call
twice. A timeout can too: the other side may have done the work before we gave up.

---

## 7. Milestone 5: workflows in the database

**Logic:** to change a workflow you had to edit a file and restart. A visual editor can't work
like that. It needs to save and load workflows while the app runs, so they moved into the
database, behind an **API**: web addresses meant for programs rather than people.

### Three new tables (`V5`)

| Table | Holds |
|---|---|
| `workflow` | Name, hook ID, on or off, current version number |
| `workflow_version` | The full definition of every save, as JSON |
| `imported_workflow` | Names already taken from the YAML file |

Saving never overwrites: it adds a version. That gives you history, and a way back.

A definition is **nodes** (each with a type, settings and a position on the canvas) and **edges**.
The position does nothing when running; it is there so the editor can redraw your layout.

### The layers

```
request ─► WorkflowController ─► WorkflowService ─► Validator
           (web: JSON, status)   (rules, transaction)    (what is wrong?)
                                        │
                                        └──► WorkflowStore (SQL only)
```

Each has one job, so the startup file import can reuse the service without going through the web.

### REST in one table

| Verb | Meaning | Example |
|---|---|---|
| `GET` | Read | `/api/workflows/3` |
| `POST` | Create, or do something | `/api/workflows/3/enable` |
| `PUT` | Replace | `/api/workflows/3` |
| `DELETE` | Remove | `/api/workflows/3` |

The reply's **status code** says what happened: 200 or 201 fine, 400 your input is wrong, 401 not
logged in, 403 missing CSRF token, 404 no such thing, 409 it clashes with what is stored, 415 the
body is labelled as the wrong kind of content.

### Validation

[Validator.java](src/main/java/com/example/flowstate/workflow/Validator.java) collects **every**
problem, each tagged with its node, so the editor can mark the right box. It checks names, the
connector and secret, step types and settings, that edges join real steps without going round in
a circle, and that expressions only read steps that lead to this one. A step on a side branch
doesn't count, as it may not have run.

A misspelled field is refused, not ignored.

### Two people, one workflow

Open a workflow in two tabs, save one, then the other: the second would silently erase the first.
So a save states which version it started from, and is refused (409) if that is no longer current.
This is called **optimistic locking**: nothing is locked while you edit; the clash is caught at
the end.

### Why events are now filed under an ID

"Store each event once" used to mean once per workflow *name*. Renaming would then let an old
event in again, so events are filed under the workflow's number, which never changes or gets
reused.

### The file's new role

[FileImport.java](src/main/java/com/example/flowstate/workflow/FileImport.java) imports each
workflow in the YAML file once. If the file stayed in charge, a restart would undo your edits or
bring back what you deleted.

---

## 8. Milestone 6: the visual editor

**Logic:** everything worked, but only for someone willing to write JSON. The goal was to build, test
and switch on a workflow without touching a file.

### Two programs, one address

The editor is a program that runs **in your browser**. The server sends it once, as files, and after
that they talk through the REST API from milestone 5.

```
Browser                               Server
 React app  ── GET /api/workflows/3 ─►  WorkflowController
 (draws,    ◄─ JSON ──────────────────
  edits)    ── PUT /api/workflows/3 ─►  validates, saves a version
```

Maven builds the browser code and puts it inside the app, so there is still one thing to start and one
login. [PageController.java](src/main/java/com/example/flowstate/api/PageController.java) answers every
page address with the same file, and the program in it looks at the address to decide what to draw.

### State: what the screen is made from

In React you don't change the screen. You change the **state** (the data) and React redraws.
[EditorPage.tsx](../flowstate-frontend/src/pages/EditorPage.tsx) holds the steps, the edges and the
name. Nothing reaches the server until you save, so "Unsaved changes" is just a comparison between the
state now and the state at the last save.

### Forms that build themselves

The editor contains no form for `email` or `http`. Each step describes its own settings in `info()`:

```java
Field.of("subject", "Subject", Kind.TEXT, true, "", "")
```

The editor asks for these descriptions (`/api/catalog`) and draws a text box, a list or a table for
each. Adding a kind of step to the server is enough for it to appear in the editor with a form.

### Picking data instead of typing it

To offer `customer → email` for clicking, the editor needs an example event. **Listen for an event**
keeps the next one that reaches the hook
([Samples.java](src/main/java/com/example/flowstate/webhook/Samples.java)). This works while the workflow
is off: the event is kept but not run. Its signature is checked as always, so a stranger can't supply it.

Clicking a name writes its expression at the cursor. The rules are in
[expressions.ts](../flowstate-frontend/src/lib/expressions.ts). Renaming a step also rewrites every
expression that mentions it.

### Testing

| Button | What happens |
|---|---|
| **Test this step** | The server carries out that one step on the draft and returns the result. Nothing is stored |
| **Test run** | Saves, then makes a normal run from the sample. The canvas asks for progress until it ends |

Both are real: a test of `email` sends an email. Pretending would prove little.

Both use the same code as live runs,
[StepRunner.java](src/main/java/com/example/flowstate/engine/StepRunner.java), which was taken out of the
engine for this. A test that used different code could pass while the real run fails.

### Unfinished work

Until now a workflow with any problem was refused. In an editor that would mean losing half-done work,
so the rule became:

| Workflow is | Saving with problems |
|---|---|
| Off | Allowed. The problems are listed, and marked on the canvas |
| On | Refused, because events are arriving for it |

Some things are always refused, such as a circle of steps, because they can't be stored sensibly. A
workflow must be free of problems before it is switched on.

### Secrets stay on the server

The editor has to list the secrets you can choose, but only their **names** leave the server. For signing
webhooks it offers only variables whose name ends in `_WEBHOOK_SECRET`. Trying it out showed why: an
unrelated variable on the machine happened to look like a valid key and was offered too.

---

## 9. Milestone 7: branches, loops and failures

**Logic:** every step ran, one after another. Real work has choices ("if paid, thank them, otherwise
remind them"), repetition ("for each item") and things that go wrong.

### Exits

A step can have several **exits**, and each arrow remembers which one it leaves from (`port`). A
finished step takes one: `true` or `false` for `if`, a case for `switch`, `error` after its last
failure. The engine has one rule for all of them:

> A step runs when everything leading to it is over, and **at least one** arrow into it was taken.

A step with no arrow taken is left out, and so, by the same rule, is what follows only from it. This
gives branching and merging without special cases.
[Engine.java](src/main/java/com/example/flowstate/engine/Engine.java) walks the steps in order and
notes the exit each took.

### Independent branches

"Parallel" means independent, not simultaneous: one worker does the steps in turn. But a branch that
is waiting or due for a retry holds back only its own followers. So each step records **when** it
should next be tried, and the job sleeps until the earliest of those times. A run is parked only when
nothing else can still happen.

### Loops

The steps reachable from a loop's `each` exit are its **body**. The engine runs the body once per item,
one item at a time, and keeps a row per step **and item** in `run_step` (`V7`). After a retry or a
restart, finished items are not done again. A list over the limit is refused: silently skipping items
would be worse than failing.

The graph still has no cycles. A loop is the engine repeating a part of it, so a workflow can't run
for ever.

### Failures

An **error path** is taken only after all retries. A **failure workflow** is a whole second workflow,
started when a run is parked, in the same transaction
([FailureWorkflow.java](src/main/java/com/example/flowstate/webhook/FailureWorkflow.java)). Its runs
are marked so they never start another one: two workflows naming each other would otherwise loop.

---

## 10. Milestone 8: schedules, Run now and templates

**Logic:** until now only an outside system could start anything. Much useful work starts from the clock
("every morning") or from you ("now"). And a blank canvas is a slow way to begin.

### Three kinds of trigger

[Trigger.java](src/main/java/com/example/flowstate/workflow/Trigger.java) says what starts a workflow:
`webhook`, `schedule` or `manual`. Workflows saved earlier have none written, which means webhook. Only a
webhook answers at its hook address.

The engine didn't change. A schedule or **Run now** makes up an event saying when it fired, and hands it
to the same intake as a webhook. So runs, retries, parking and replay work for all three.

### Cron

A schedule is written as five fields, the old Unix **cron** form: minute, hour, day of month, month, day
of week. `*` means every. The time zone matters: "09:00" must stay 09:00 when the clocks change, so the
next time is worked out on the local clock each time, not by adding 24 hours.

### Knowing when to fire

The `workflow_schedule` table (`V8`) holds one row per switched-on scheduled workflow, with `next_at`.
Each second [ScheduleFirer.java](src/main/java/com/example/flowstate/schedule/ScheduleFirer.java) looks
for rows whose time has come, and in **one transaction** stores the event, run and job and moves
`next_at` on.

| Problem | Defence |
|---|---|
| Crash between starting a run and moving on | One transaction: both happen or neither |
| Two checks see the same row | `for update skip locked`: the second passes it by |
| The server was off for three days | One run, then on to the next future time |
| Renaming a workflow just before it is due | `next_at` is only recalculated if the schedule or zone changed |

Because the time is kept in the database and not in memory, a restart forgets nothing.

### Templates

A template is a YAML file in [templates/](src/main/resources/templates) holding a workflow with blanks:

```yaml
url: "[[url]]"
```

`[[name]]` is filled in **once**, when the workflow is made. `{{...}}` is read at every run. The file is
read first and the values put in afterwards, so a value containing quotes or new lines can't change the
workflow's shape. [Templates.java](src/main/java/com/example/flowstate/workflow/Templates.java) does this,
and the result is an ordinary workflow, switched off, that you can edit.

The daily digest needed one new function: `lines(list, 'field')` puts one field of each item on its own
line, turning a loop's results into the body of an email.

**A limit to understand:** the uptime check is built from ordinary steps, so a failing address is retried
for about 71 minutes before the error path sends the email. It isn't a quick alarm.

---

## 11. Milestone 9: connections

**Logic:** useful APIs want to know who is asking. Until now the only way was a token in an environment
variable, which means editing a file and restarting, and doesn't work for apps whose tokens change every hour.
A **connection** is a named, stored permission to use an account elsewhere. A step just says which one.

### Two ways to be let in

| Kind | Like | How it works |
|---|---|---|
| **API key** | A spare house key | You copy it from the app. It works until you cancel it |
| **OAuth2** | A visitor's pass from the front desk | You sign in *at the app*, which then gives Flowstate a pass. Flowstate never sees your password |

### The OAuth2 dance

```
You ─► "Connect" ─► Flowstate makes up a secret state and verifier, and remembers them
You ─► the app's own page ─► you press Allow
App ─► sends your browser back to /oauth/callback/{app} with a code and the state
Flowstate ─► gives the app the code + verifier + its own client secret ─► gets the tokens
```

| Attack | Defence |
|---|---|
| Someone tricks you into finishing *their* sign-in | The **state** must be one this server made, works once, and ends after 10 minutes |
| Someone steals the code on its way back | **PKCE**: the code is useless without the verifier, which never left the server |
| One app passes off its answer as another's | Each app has its own callback address, checked against the state |
| A stranger opens the callback address | It needs your login, like every page |

Spring Security speaks the protocol; [OAuthClient.java](src/main/java/com/example/flowstate/connection/OAuthClient.java)
wraps it. One surprise there: Spring treats a token without a stated lifetime as ending after one second, so we
note whether the app gave one.

### Storing it

[Vault.java](src/main/java/com/example/flowstate/connection/Vault.java) encrypts with **AES-256-GCM**, using a key
from the environment. Someone with only a copy of the database can read nothing. GCM also notices any change, and
each connection's number is mixed in, so swapping two rows doesn't work either. The API returns names and hosts,
never keys or tokens.

**A limit to understand:** lose `FLOWSTATE_ENCRYPTION_KEY` and every connection has to be made again.

### Where it may go

Every connection has a list of **hosts**. For an app the connector declares them; for a plain API key you do.
[HttpStep.java](src/main/java/com/example/flowstate/engine/steps/HttpStep.java) checks scheme, host and port when
you save *and* just before sending, so a mistake in a workflow can't hand your token to someone else. The token is
replaced by `[secret]` in what is recorded.

### Renewing

An **access token** often lasts an hour. A **refresh token** gets the next one, and many apps accept each refresh
token only once. If two runs renewed at the same time, the second would look like a thief and the app would cancel
everything. So [Connections.java](src/main/java/com/example/flowstate/connection/Connections.java) locks the
connection's row, looks again whether renewal is still needed, and only then asks. If an app refuses a token early
(401), it is renewed once and the request sent again.

### When access is withdrawn

If the app answers `invalid_grant`, only you can fix it. Retrying is pointless, and parking would need you to replay
each run. So there is a new state, **paused**:

```
running ─► paused ─► (you reconnect) ─► queued ─► running
```

The attempt isn't counted, the error path isn't taken, and other branches carry on. Reconnecting wakes every run
held by that connection ([Resume.java](src/main/java/com/example/flowstate/engine/Resume.java)).

The delicate moment is reconnecting just as a run is being put aside: each could miss the other, and the run would
sleep for ever. Both therefore lock the connection's row first, so one always sees what the other did.

### Trying it

No real app is connected yet, so the tests bring a **mock provider**, a small stand-in as strict as a real one.
`./mvnw spring-boot:test-run` starts the app with it, on a throwaway database.

---

## 12. Milestone 10: running it for real

### The logic

Until now the app ran on your own computer. A real app can only send events to a public `https`
address, so it has to run on a server, and a server on the internet has to look after itself: stop
password guessing, survive a lost disk, say when something is wrong and not grow for ever.

### The technology

Four containers, described in [compose.prod.yaml](compose.prod.yaml):

| Container | Job |
|---|---|
| `proxy` (Caddy) | The only one reachable from outside. Gets the HTTPS certificate and passes requests on |
| `app` | Flowstate, built by the [Dockerfile](Dockerfile), run as an ordinary user |
| `postgres` | The database |
| `backup` | Writes a dump every night and keeps 14 days |

The encryption key lives in `.env`, never in the database, so a stolen backup does not give away
tokens. It also means **you must keep your own copy of the key**: a backup cannot bring it back.

### The code

- **Sign-in limit** ([LoginThrottle](src/main/java/com/example/flowstate/security/LoginThrottle.java)):
  five tries per address, counted *before* the password is checked so that guesses sent at the same
  moment count. Per address, so a stranger guessing does not lock you out. The proxy overwrites the
  caller's `X-Forwarded-For`, so the address cannot be faked. IPv6 addresses count per network.
  Behind Docker without IPv6 set up, and in Docker Desktop, several callers can appear as one address.
- **Health:** `/actuator/health` answers `UP` or `DOWN` without a login. A mail server that is down
  does not count.
- **Parked runs** ([ParkedRunAlert](src/main/java/com/example/flowstate/maintenance/ParkedRunAlert.java)):
  emails names and a link, never data. If sending fails it is logged and not tried again; the run
  list still shows the run.
- **Old data** ([OldEvents](src/main/java/com/example/flowstate/maintenance/OldEvents.java)): hourly,
  deletes events whose run ended over 30 days ago. Unfinished runs stay.
- **Restore** ([deploy/restore.sh](deploy/restore.sh)): loads the dump into a second database, and
  only if that works swaps the two.

Tried on this computer with the real containers: HTTPS with a local certificate, the sign-in limit, a
run that parked and sent its email to a stand-in mail server, and a restore of both a good and a
broken file. Not tried: a public certificate, which needs a real domain.

---

## 13. Milestone 11: waiting for an event

### The logic

Until now a run could only pause for a fixed time. Now it can pause until something happens: send an
invoice, then wait for the payment. It goes on by the **received** exit when a matching event arrives,
or by the **timeout** exit when the deadline passes.

A matching event is one whose chosen field equals a value from the run, such as the order number.
If two runs wait for the same value, both go on.

### The technology

A wait step has its own secret web address, signed for like a trigger's. Nothing sits and waits: the
run is saved in the database with a deadline, and its job sleeps. An arriving event wakes the job.

Two awkward moments are handled with a database lock per address:

- **The event beats the run to it.** Every valid event is stored, so a run that starts waiting a
  moment later still finds it. Events from before the run began are ignored.
- **The event and the deadline collide.** Only one side holds the lock at a time, and a wait's exit
  is written once. An event received before the deadline wins.

### The code

| File | Job |
|---|---|
| [WaitStep](src/main/java/com/example/flowstate/engine/steps/WaitStep.java) | The step and its settings |
| [Waits](src/main/java/com/example/flowstate/waiting/Waits.java) | Starting a wait, receiving events, choosing the exit |
| [Engine](src/main/java/com/example/flowstate/engine/Engine.java) | Holds the run and carries on by the chosen exit |
| [V10__wait.sql](src/main/resources/db/migration/V10__wait.sql) | The `wait_event` and `run_wait` tables |

Events sent to waits are deleted after the same 30 days as other old data.

Tried with the running app and a local stand-in for the invoice service: a test of the step, a
restart while a run waited, an event for another order, the matching payment, and a timeout.

---

## 14. Milestone 12: undoing a run

### The logic

A workflow that made three invoices by mistake can take them back. Each web request step may carry a
second request that reverses it. From the run's page you press Undo, read what will be sent, and
confirm. Requests go out newest first.

Some things can't be taken back, such as an email, and the list says so.

The rule behind the design: **never send the same undo twice without being asked.** Three outcomes
are kept apart:

| Outcome | Means | What happens next |
|---|---|---|
| Done | The other system accepted it | On to the next one |
| Failed | It certainly did nothing: refused, or never sent | Stops. You can try again |
| Unknown | It may or may not have acted | Stops. You look, and say which |

### The technology

The request is marked "sending" in the database **before** it goes out. If the app dies halfway, the
mark is still there on restart, so the app knows not to guess.

Nothing secret is stored. The list you see is written with `[secret]` where a key would be, and the
real request is worked out again at the moment of sending, from the run's own saved copy of the
workflow. That is also why editing a workflow doesn't change old runs.

### The code

| File | Job |
|---|---|
| [UndoPlan](src/main/java/com/example/flowstate/undo/UndoPlan.java) | Works out what an undo consists of |
| [Undoer](src/main/java/com/example/flowstate/undo/Undoer.java) | Sends the requests one at a time |
| [UndoService](src/main/java/com/example/flowstate/undo/UndoService.java) | Preview, confirm and your decisions |
| [HttpStep](src/main/java/com/example/flowstate/engine/steps/HttpStep.java) | Sends it, and says whether a failure is certain |
| [V11__undo.sql](src/main/resources/db/migration/V11__undo.sql) | The `undo`, `undo_action` and `undo_record` tables |

Tried with the running app and a local stand-in: a preview, a refusal and a second try, and killing
the app in the middle of a request. That request was not sent again.

---

## 15. Milestone 13: Slack

The first real app. Everything about it is in `connectors/slack/`; the core still names no app.

| File | What it does |
|---|---|
| `SlackConnector` | Sign-in addresses, the permissions asked for, who may be sent the token |
| `SlackVerifier` | Checks Slack's signature (`v0:time:body`, 5 minutes) and answers its address check |
| `SendMessageStep`, `AddReactionStep` | The two steps |
| `SlackStep` | What they share: sending through the `http` step, and reading Slack's `"ok": false` |

**Signing in** uses PKCE with no client secret: a random value made for this one sign-in proves that the
code comes back to whoever asked for it.

**An event** reaches the workflow's address. Slack first checks the address by sending a value to echo,
which works even while the workflow is off. Events sent again carry the same ID and run once.

**Sending** reuses the `http` step, so the token goes only to Slack and never into run history. Slack
reports failures inside a successful answer, so the step reads it: the run fails, or, if access was
withdrawn, pauses until you reconnect. A rate limit is retried like any failure, with the usual delays.

Changes outside the package: the address check (`WebhookVerifier.handshake`), public OAuth2 clients and
Slack's token type (`Auth.OAuth2`), `Accounts.lost`, "can't undo" for such steps (`Step.actsOutside`),
and a template's own connector.

---

### More apps: webhooks only

GitHub, Stripe, HubSpot and Instagram each have a package with a connector and a verifier, plus one
template that posts to Slack. They have no sign-in and no steps of their own.

| App | What is signed | How a repeat is recognised |
|---|---|---|
| GitHub | the body | the signature |
| Stripe | timestamp and body, 5 minutes | the event's `id` |
| HubSpot | method, public address, body and timestamp, 5 minutes | the events in the batch |
| Instagram | the body | the signature |

Two additions to `WebhookVerifier` serve them, neither naming an app: a `verify` that is also given the
public address, and `challenge`, which answers a `GET /hooks/{id}` that checks an address. None of the
four has been tried against the real service.

### Milestone 16: accounts

| Piece | Job |
|---|---|
| `app_user`, `account_token` (migration 12) | Who can sign in, and the links sent by email |
| `AccountService` | Sends links, sets passwords, deletes accounts |
| `AccountController` | The sign-in, sign-up, password and account pages, as plain HTML |
| `OwnerConfig` | Finds the owner in the environment and everyone else in the database |

A password is only ever chosen through an emailed link, so nobody can set one for an address they cannot
read. Only a hash of the link is stored. The answer to "send me a link" is the same whether or not an
account exists, and one address is sent at most one email every two minutes. Sign-up is off unless
`FLOWSTATE_SIGNUP_OPEN` is true.

### Milestone 17: whose data is whose

Migration 13 puts an `owner_id` on `workflow`, `connection`, `oauth_state` and `webhook_event` (runs and
undos belong to whoever their event does). What existed became the owner's.

`CurrentUser` answers "for whom?": in a request, the account signed in; in a job, the account that owns
what the job is about (`user.as(owner, ...)` in the workers and the scheduler). With neither, it refuses.
The stores put it in every query, so another account's record is simply not found (404). The exception is
looking up a hook address, which is how a sender names a workflow.

### Milestone 18: secrets per user

Each account saves its own secrets under **Connections**: signing secrets for webhooks (names ending in
`_WEBHOOK_SECRET`) and the values `{{secret.NAME}}` reads. [UserSecrets.java](src/main/java/com/example/flowstate/secret/UserSecrets.java)
keeps them in `user_secret`, encrypted like connection keys, and the API only ever gives back names. A hook
address is checked with the secret of whoever owns the workflow.

The server's own variables are still read for the **owner**, who put them there, so the owner's workflows
carry on unchanged. Nobody else can name, list or use one.

### Milestone 19: safe for strangers

**The network.** An `http` step of anyone but the owner may only reach addresses on the internet: not this
server (`127.0.0.1`), not its network (`10.x`, `192.168.x`), not the cloud's settings address
(`169.254.169.254`). Checking the name first and connecting afterwards would not do, because a name can
answer differently the second time. So [GuardedClient.java](src/main/java/com/example/flowstate/engine/steps/GuardedClient.java)
resolves the name itself and connects to exactly the addresses that passed.

**Email.** The server's mail account writes to another user only at their own sign-in address.

**Limits** for one account, set in `application.properties`; the owner has none:

| Limit | Default |
|---|---|
| Workflows | 50 |
| Runs started in 24 hours | 1000 |
| Stored event and step data | 50 MB |
| Emails in 24 hours | 50 |
| Saved secrets | 50 |
| Runs being worked on at once | 3 |

An event over the limit is answered `429`, so the sender knows it was not taken. A run over the share of
workers goes to the back of the queue. Saved workflow versions and editor samples are not counted in the
stored data.

**Terms and privacy.** [LegalPages.java](src/main/java/com/example/flowstate/security/LegalPages.java) serves
`/terms` and `/privacy` to anyone, and signing up needs a tick to agree. Sign-up cannot be opened until the
operator's name and contact email are set. The pages describe what the code keeps, so change them when that
changes.

**Suspending.** The owner's **Account** page lists the other accounts. A suspended one cannot sign in, its
hook addresses answer 404, and its waiting runs are held. Nothing is deleted.

### Milestone 20, first part: the GitHub App

**The logic.** A repository webhook is set up by hand, for one repository, with a secret the whole server
shares. A **GitHub App** is registered once by whoever runs the server. Each user then presses
**Connect GitHub**, installs the app on their account, and every event from the repositories they chose
arrives without anything else to set up. A workflow started by an **App event** takes all of them or the
kinds ticked. Only events that happen while it is on start a run.

**The technology.** GitHub sends everything from every installation to one address, `/hooks/app/github`,
signed with the app's one secret. Each event says which **installation** it is from, and a header,
`X-GitHub-Event`, says what kind it is. So the only question is whose installation it is, and the browser
cannot be believed about that: the number GitHub puts in the address after installing could be typed by
anyone. Instead the user **signs in** with GitHub (OAuth2 with PKCE and single-use state), and the server
asks GitHub which installations they can reach. Of those it keeps their own account's, and organisations'
only if they are an **admin** there, since an organisation's events show more than an ordinary member may
see. The sign-in token is then thrown away.

**The code.** The core names no app: `AppEvents` (in `connector`) is what an app of this kind provides, and
`GithubApp` is GitHub's. `installation/` stores who has what (`app_installation`, migration 14).
`AppEventController` checks the signature on the raw body, then saves and queues a run for each matching
workflow of each owner, all in one transaction. `webhook_event` and `workflow_sample` gained a `kind`
column, which steps read as `{{trigger.event}}`.

**Limits.** Someone who stops being an organisation's admin keeps receiving its events until they connect
again or disconnect. Registering webhooks for other apps is still to come.

### Milestone 20, second part: one Slack app for everyone

Before this, a Slack app could start only one workflow, whose address was pasted into Slack. Now all events
come to `/hooks/app/slack`, signed with the app's signing secret, and each names its **workspace**.

Connecting Slack is also what installs the app, so nothing extra is pressed. When Slack hands over the
token it says which workspace it is for, and that answer comes straight from Slack, not through the browser.
[SlackEvents.java](src/main/java/com/example/flowstate/connectors/slack/SlackEvents.java) then asks whether
whoever connected is an admin there. Only then is the workspace recorded for them: its events show what the
bot sees, which may take in channels an ordinary member is not in.

An event starts the workflows of everyone who connected its workspace and asked for that kind. What the bot
did itself starts nothing, or a workflow that replies would reply to itself for ever. Neither do edits, joins
or private conversations. Removing the app from the workspace ends it.

---

## 16. Testing

Tests are written **first**: code that states what should happen, then the code that makes it
happen. There were 22 tests after milestone 1, 73 after milestone 2, 93 after milestone 3, 166 after
milestone 4, 177 after milestone 5 (some file-reading tests were replaced) and 184 after milestone 6,
plus 43 for the browser side. Milestone 7
brought them to 199 and 49, and milestone 8 to 221 and 52, and milestone 9 to 268 and 64. Milestone 10 brought the server ones to 284, milestone 11 to 302 and 67, and milestone 12 to 317 and 70, and milestone 13 to 327 server tests, with a mock Slack. The browser-side ones use a simulated browser, so they check behaviour, not looks.
They cover forged signatures, oversized bodies, duplicates, rollback, retries, parking, replay,
expressions and each step. The `http` tests run against a small local web server, and the email
tests use a stand-in that records instead of sending.

Each milestone was also checked by running the built app and sending it real requests. For
milestone 4 that used a local stand-in API and mail server, not real outside services. For
milestone 5 it included upgrading a database that the milestone 4 app had written to.

```bash
./mvnw test
```

---

## 17. Try it

1. Create `.env` as described in [README.md](README.md), start the app, open http://localhost:8080 and
   log in.
2. Press **New workflow** and choose `EXAMPLE_WEBHOOK_SECRET` as the signing secret. Copy the address; the
   long part after `/hooks/` is the hook ID. Press **Listen for an event**.
3. In a second terminal, in the project folder, send a signed event. Replace `PASTE_HOOK_ID`:

```bash
set -a; source .env; set +a
HOOK=PASTE_HOOK_ID
BODY='{"hello":"world"}'; TS=$(date +%s); ID=evt_$TS
KEY=$(echo "${EXAMPLE_WEBHOOK_SECRET#whsec_}" | base64 -d | xxd -p -c 256)
SIG=$(printf '%s' "$ID.$TS.$BODY" | openssl dgst -sha256 -mac HMAC -macopt hexkey:$KEY -binary | base64)
curl -i http://127.0.0.1:8080/hooks/$HOOK -H "webhook-id: $ID" -H "webhook-timestamp: $TS" -H "webhook-signature: v1,$SIG" -d "$BODY"
```

Expect `202`, and the event appears in the editor. Change one character of `BODY` in the `curl` line
only, and you get `401`.

4. Click **Set data**, press **Add**, name the value `greeting`, click into its value and then click
   `hello` in the data below. Press **Test this step**.
5. Add a **Log** step, press **Test run** and watch both steps turn green. Then switch the workflow on and
   send the event again: it shows up under **Runs**.

---

## 18. Not built yet

Accounts for other people are planned (milestones 16 to 21 in [PLAN.md](PLAN.md)). Until then there is one
user, and the app must not be opened to strangers.

- Putting it on a real server: everything is ready and was tried on this computer, but no server or
  domain has been set up.
- Copying backups to another machine automatically.
- Changing the encryption key without reconnecting everything.
- Loops inside loops.
- Undoing many runs at once, undoing by itself, or noticing that someone else edited a record.
- Waiting for an event inside a loop, or one address shared by several workflows.
- Polling triggers (milestone 14) and more apps (15).
- Slack token rotation, and taking back a sent message.
- Slack allows one event URL per app, while there is one hook per workflow. Not handled yet.

The full list is in [PLAN.md](PLAN.md).

---

## Log

| Date | What changed |
|---|---|
| 2026-12-26 | Guide created, covering milestones 1 to 3 |
| 2026-12-27 | Milestone 4: expressions, `set`, `filter`, `http`, `email`, `delay`, secrets |
| 2026-12-27 | Milestone 5: workflows and versions in the database, REST API, YAML import and export |
| 2026-12-27 | Milestone 6: visual editor in `flowstate-frontend`, sample events, step tests, test runs, unfinished drafts |
| 2026-12-27 | Milestone 7: `if`, `switch`, `loop`, `merge`, independent branches, error paths, failure workflows |
| 2026-12-27 | Milestone 8: schedule and manual triggers, Run now, seven templates, `lines` function |
| 2026-12-27 | Milestone 9: connections by OAuth2 and API key, encrypted storage, `connection` in `http` steps, paused runs, connections page |
| 2026-12-27 | Milestone 10: container image, production Compose file with HTTPS, sign-in limit, health check, parked-run email, deletion of old data, backups and restore |
| 2026-12-27 | Plan: added wait for event (milestone 11) and undo a run (12); first real app and more apps moved to 13 and 14 |
| 2026-12-27 | Milestone 11: `wait` step with `received` and `timeout` exits, signed event addresses, early events, run page shows what is awaited |
| 2026-12-27 | Milestone 12: undo requests on `http` steps, preview and confirm, unknown outcomes left to the owner, record of who undid what |
| 2026-12-30 | Milestone 13: Slack sign-in, events, send message and add reaction, two templates; polling triggers moved to 14 |
| 2026-12-31 | Incoming webhooks for GitHub, Stripe, HubSpot and Instagram, with a template each; timestamp rule relaxed for GitHub and Instagram |
| 2026-12-31 | Plan: open sign-up agreed, milestones 16 to 21. Milestone 16: accounts, emailed password links, sign-up off by default |
| 2026-12-31 | Milestone 17: every workflow, run and connection belongs to an account |
| 2027-01-02 | Milestone 20, first part: GitHub App, **Connect GitHub**, and an App event trigger |
| 2027-01-02 | Milestones 18 and 19: secrets per user, private addresses refused, limits, fair share of workers, suspension |
| 2027-01-02 | Stage E, first part: terms and privacy pages, a box to agree at sign-up |
| 2027-01-02 | Stage F: one Slack app for every workspace, with events to tick. Not yet tried against real Slack |
