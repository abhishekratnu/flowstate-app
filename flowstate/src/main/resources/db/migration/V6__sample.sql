-- The event the editor maps data from: captured from the hook while listening, or typed in.
create table workflow_sample (
    workflow_id     bigint primary key references workflow (id) on delete cascade,
    listening_until timestamptz,
    body            bytea,
    received_at     timestamptz
);
