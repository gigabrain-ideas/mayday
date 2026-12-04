-- One history for alerts and incidents: the incident timeline and the alert updates become activity.
alter table timeline rename to activity;
alter table timeline_data rename to activity_data;
alter table activity rename column incident_id to subject_id;
alter table activity drop constraint timeline_incident_id_fkey;
alter table activity add column subject_type text not null default 'INCIDENT' check (subject_type in ('ALERT', 'INCIDENT'));
alter table activity alter column subject_type drop default;
drop index timeline_incident;
create index activity_subject on activity (subject_type, subject_id, at, id);

insert into activity (id, subject_type, subject_id, at, kind, actor_kind, actor_user_id, actor_agent_id, actor_ref, actor_name, actor_on_behalf_of, text)
select gen_random_uuid(), 'ALERT', alert_id, at, case when text = 'Acknowledged.' then 'ACKNOWLEDGED' else 'NOTE' end,
    actor_kind, actor_user_id, actor_agent_id, actor_ref, actor_name, actor_on_behalf_of, text
from alert_updates order by alert_id, ordinal;
drop table alert_updates;
