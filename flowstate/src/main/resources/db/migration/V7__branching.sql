-- A step in a loop has one row per item; -1 is a step outside any loop.
alter table run_step add column item int not null default -1;
alter table run_step drop constraint run_step_pkey;
alter table run_step add primary key (run_id, node_id, item);

-- The exit a step left by, and whether its failure was passed on to an error path.
alter table run_step add column port text;
alter table run_step add column handled boolean not null default false;

-- A run of a failure workflow never starts another, so that two cannot keep starting each other.
alter table run add column failure_handler boolean not null default false;
