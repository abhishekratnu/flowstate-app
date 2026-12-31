-- Who can sign in. The owner's password stays in the environment; the row is there to own things.
create table app_user (
    id            bigint generated always as identity primary key,
    login         text        not null unique,
    password_hash text,
    owner         boolean     not null default false,
    created_at    timestamptz not null default now()
);

-- A link sent by email, to set a password. Only its hash is kept.
create table account_token (
    token_hash bytea       primary key,
    email      text        not null,
    created_at timestamptz not null default now(),
    expires_at timestamptz not null
);
create index account_token_email_idx on account_token (email);
