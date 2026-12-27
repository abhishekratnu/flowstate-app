-- One row for each scheduled workflow that is switched on: when it next runs.
create table workflow_schedule (
    workflow_id bigint      primary key references workflow (id) on delete cascade,
    cron        text        not null,
    time_zone   text        not null,
    next_at     timestamptz not null
);

create index workflow_schedule_next_at_idx on workflow_schedule (next_at);
