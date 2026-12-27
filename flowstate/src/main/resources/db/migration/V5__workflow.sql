create table workflow (
    id         bigint generated always as identity primary key,
    name       text        not null unique,
    hook_id    text        not null unique,
    enabled    boolean     not null default false,
    version    int         not null,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);

-- Every saved version. The current one is the row whose number is in workflow.version.
create table workflow_version (
    workflow_id bigint      not null references workflow (id) on delete cascade,
    version     int         not null,
    definition  jsonb       not null,
    created_at  timestamptz not null default now(),
    primary key (workflow_id, version)
);

-- Names already taken from the workflow file, so a restart does not bring back a deleted or edited one.
create table imported_workflow (
    name text primary key
);

-- An event ID is stored once per workflow, whatever the workflow is now called.
-- No foreign key: events and their runs outlive a deleted workflow.
alter table webhook_event add column workflow_id bigint;
alter table webhook_event drop constraint webhook_event_workflow_event_id_key;
alter table webhook_event add constraint webhook_event_workflow_id_event_id_key unique (workflow_id, event_id);
