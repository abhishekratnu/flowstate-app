-- A delay leaves its step, and the run, waiting. A filter that did not pass stops what follows it.
alter table run drop constraint run_status_check;
alter table run add constraint run_status_check
    check (status in ('queued', 'running', 'waiting', 'retrying', 'succeeded', 'parked'));

alter table run_step drop constraint run_step_status_check;
alter table run_step add constraint run_step_status_check
    check (status in ('running', 'waiting', 'succeeded', 'failed'));

alter table run_step add column stops boolean not null default false;
alter table run_step add column resume_at timestamptz;
