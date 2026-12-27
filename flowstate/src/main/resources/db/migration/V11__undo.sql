-- The order steps finished in, which is undone backwards, and the connection an undo will use.
create sequence run_step_done;
alter table run_step add column done_order bigint;
alter table run_step add column undo_connection bigint;

-- One per run that has been asked to be undone.
create table undo (
    run_id       bigint      primary key references run (id) on delete cascade,
    status       text        not null check (status in ('queued', 'running', 'stopped', 'done')),
    requested_by text        not null,
    requested_at timestamptz not null default now(),
    finished_at  timestamptz
);

-- What it consists of, as previewed. Secrets are never written: the request is worked out again when sent.
create table undo_action (
    id       bigint generated always as identity primary key,
    run_id   bigint not null references undo (run_id) on delete cascade,
    position int    not null,
    node_id  text   not null,
    item     int    not null,
    status   text   not null check (status in ('cant', 'pending', 'sending', 'done', 'failed', 'unknown')),
    method   text,
    url      text,
    body     text,
    note     text,
    unique (run_id, position)
);

-- Who did what, and when.
create table undo_record (
    id     bigint generated always as identity primary key,
    run_id bigint      not null references undo (run_id) on delete cascade,
    at     timestamptz not null default now(),
    who    text        not null,
    what   text        not null
);
create index undo_record_run_idx on undo_record (run_id, id);
