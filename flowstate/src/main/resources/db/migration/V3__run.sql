-- One run per accepted event, with the graph as it was when the run was created.
create table run (
    id          bigint generated always as identity primary key,
    event_id    bigint      not null unique references webhook_event (id) on delete cascade,
    workflow    text        not null,
    graph       jsonb       not null,
    status      text        not null default 'queued'
                check (status in ('queued', 'running', 'retrying', 'succeeded', 'parked')),
    created_at  timestamptz not null default now(),
    finished_at timestamptz
);

-- One row per node that has been started. Attempts are counted before the step runs.
create table run_step (
    run_id      bigint      not null references run (id) on delete cascade,
    node_id     text        not null,
    type        text        not null,
    status      text        not null check (status in ('running', 'succeeded', 'failed')),
    attempts    int         not null,
    output      jsonb,
    error       text,
    started_at  timestamptz not null default now(),
    finished_at timestamptz,
    primary key (run_id, node_id)
);
