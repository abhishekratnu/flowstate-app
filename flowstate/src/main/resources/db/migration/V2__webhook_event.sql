-- One row per accepted event. The unique constraint is what stores each event ID once.
create table webhook_event (
    id          bigint generated always as identity primary key,
    workflow    text        not null,
    event_id    text        not null,
    body        bytea       not null,
    received_at timestamptz not null default now(),
    unique (workflow, event_id)
);
