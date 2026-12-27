-- Every signed event sent to the address of a wait step. Kept even if no run waits for it yet, so
-- that one arriving just before a run starts waiting is not lost.
create table wait_event (
    id          bigint generated always as identity primary key,
    address     text        not null,
    event_id    text        not null,
    body        bytea       not null,
    received_at timestamptz not null default now(),
    unique (address, event_id)
);
create index wait_event_received_at_idx on wait_event (received_at);

-- One row for each wait step a run has reached. It keeps what it needs, so that editing or deleting
-- the workflow does not change what a waiting run waits for.
create table run_wait (
    run_id     bigint      not null references run (id) on delete cascade,
    node_id    text        not null,
    address    text        not null,
    secret_env text        not null,
    connector  text        not null,
    field      text        not null,
    expected   text        not null,
    deadline   timestamptz not null,
    -- the matching event, once one has arrived
    event_ref  bigint      references wait_event (id) on delete set null,
    -- the exit taken, set once
    outcome    text        check (outcome in ('received', 'timeout')),
    primary key (run_id, node_id)
);
create index run_wait_open_idx on run_wait (address) where outcome is null;
