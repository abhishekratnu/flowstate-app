-- Everything belongs to an account. What exists becomes the owner's. The owner's row is given its login at startup.
insert into app_user (login, owner) select '', true where not exists (select 1 from app_user where owner);

alter table workflow add column owner_id bigint references app_user (id) on delete cascade;
alter table connection add column owner_id bigint references app_user (id) on delete cascade;
alter table oauth_state add column owner_id bigint references app_user (id) on delete cascade;
-- runs and undos belong to whoever their event does
alter table webhook_event add column owner_id bigint references app_user (id) on delete cascade;

update workflow set owner_id = (select id from app_user where owner);
update connection set owner_id = (select id from app_user where owner);
update oauth_state set owner_id = (select id from app_user where owner);
update webhook_event set owner_id = (select id from app_user where owner);

alter table workflow alter column owner_id set not null;
alter table connection alter column owner_id set not null;
alter table oauth_state alter column owner_id set not null;
alter table webhook_event alter column owner_id set not null;

-- a name is one's own
alter table workflow drop constraint workflow_name_key;
alter table workflow add constraint workflow_owner_id_name_key unique (owner_id, name);
alter table connection drop constraint connection_name_key;
alter table connection add constraint connection_owner_id_name_key unique (owner_id, name);
create index webhook_event_owner_id_idx on webhook_event (owner_id);
