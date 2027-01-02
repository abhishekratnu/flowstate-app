-- Secrets a user saves: webhook signing secrets and what {{secret.NAME}} reads. Encrypted.
create table user_secret (
    owner_id bigint      not null references app_user (id) on delete cascade,
    name     text        not null,
    value    bytea       not null,
    saved_at timestamptz not null default now(),
    primary key (owner_id, name)
);

alter table app_user add column suspended boolean not null default false;

-- so that what a wait has received counts towards its owner's stored data
alter table wait_event add column owner_id bigint references app_user (id) on delete cascade;

-- for the number of emails a day
create table sent_email (
    owner_id bigint      not null references app_user (id) on delete cascade,
    sent_at  timestamptz not null default now()
);
create index sent_email_owner_id_idx on sent_email (owner_id, sent_at);
