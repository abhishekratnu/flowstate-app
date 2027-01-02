-- An app installed on someone's account at the app's side, and whose events are therefore theirs.
create table app_installation (
    id          bigint      generated always as identity primary key,
    owner_id    bigint      not null references app_user (id) on delete cascade,
    app         text        not null,
    external_id text        not null,
    account     text        not null,
    suspended   boolean     not null default false,
    created_at  timestamptz not null default now(),
    unique (owner_id, app, external_id)
);
create index app_installation_external_idx on app_installation (app, external_id);

-- A sign-in under way. Used once.
create table install_state (
    state_hash  bytea       primary key,
    owner_id    bigint      not null references app_user (id) on delete cascade,
    app         text        not null,
    -- whether the app has just been installed, so that finding nothing is final
    after_setup boolean     not null,
    expires_at  timestamptz not null
);

-- what kind of event it was, for an app that says so outside the body
alter table webhook_event add column kind text;
alter table workflow_sample add column kind text;
