-- Historic volume: 30 days x 10K alerts/day (resolved) and 3,000 closed incidents with 5 timeline notes each.
-- The rows look like the rows that Mayday writes. Mayday must have created the schema, the demo teams and the demo administrator.
-- The settings seed.alerts and seed.incidents change the volume. Plain SQL only: the contract test runs this file through JDBC.
create temp table size as select
  coalesce(nullif(current_setting('seed.alerts', true), ''), '298000')::int as alerts,
  coalesce(nullif(current_setting('seed.incidents', true), ''), '3000')::int as incidents;
create temp table t as select id, row_number() over (order by id) - 1 as n, count(*) over () as teams from teams;
create temp table admin as select actor_id('USER', id, null, null, null, null) as actor from users where email = 'admin@example.com';

create temp table a as
select md5('alert' || g)::uuid as id, g, t.id as team, now() - interval '30 days' + (g * interval '30 days' / (size.alerts + 2000)) as first_seen
from size cross join generate_series(1, size.alerts) g join t on t.n = g % t.teams;

insert into alerts (id, fingerprint, source, title, description, severity, status, team_key, first_seen_at, last_seen_at, firing_since, count,
  resolved_at, resolved_by, version)
select id, md5('fp' || g), 'prometheus', 'History alert ' || g || ' on svc-' || (g % 50), 'Synthetic history',
  (array['SEV1','SEV2','SEV3','SEV3','SEV4','SEV4','SEV4','SEV5'])[1 + g % 8], 'RESOLVED', team::text,
  first_seen, first_seen + interval '7 min', first_seen, 1 + g % 5, first_seen + interval '20 min', prometheus, 2
from a cross join actor_id('SYSTEM', null, null, 'prometheus', 'prometheus', null) prometheus;
insert into alert_teams (alert_id, team_id, ordinal) select id, team, 0 from a;
insert into alert_labels (alert_id, key, value)
select id, l.key, l.value from a cross join lateral (values ('service', 'svc-' || (g % 50)), ('region', 'eu-west-1')) l (key, value);
insert into activity (id, subject_type, subject_id, at, kind, actor, text)
select md5(id::text || e.kind)::uuid, 'ALERT', id, first_seen + e.after, e.kind, prometheus, e.text
from a cross join actor_id('SYSTEM', null, null, 'prometheus', 'prometheus', null) prometheus cross join (values ('ALERT', interval '0', 'Alert from prometheus.'), ('RESOLUTION', interval '20 min', 'Resolved.')) e (kind, after, text);

create temp table i as
select md5('incident' || g)::uuid as id, g, t.id as team, now() - interval '30 days' + (g * interval '29 days' / size.incidents) as reported
from size cross join generate_series(1, size.incidents) g join t on t.n = g % t.teams;

insert into incidents (id, key_prefix, number, title, description, severity, status, reported_at, resolved_at, postmortem_required, resolution_notes,
  created_by, created_at, updated_at, version)
select id, 'INC', nextval('incident_number'), 'History incident ' || g || ' degraded svc-' || (g % 50), 'Synthetic history incident.',
  (array['SEV1','SEV2','SEV2','SEV3','SEV3','SEV4'])[1 + g % 6], 'CLOSED', reported, reported + interval '2 hours', false, '',
  mayday, reported, reported + interval '3 hours', 3
from (select * from i order by g) i cross join actor_id('SYSTEM', null, null, 'system', 'Mayday', null) mayday;
insert into incident_teams (incident_id, team_id, ordinal) select id, team, 0 from i;
insert into incident_labels (incident_id, key, value) select id, 'service', 'svc-' || (g % 50) from i;

insert into activity (id, subject_type, subject_id, at, kind, actor, text)
select md5(i.id::text || e)::uuid, 'INCIDENT', i.id, reported + e * interval '20 min', 'NOTE', admin.actor, 'Synthetic timeline note ' || e
from i cross join generate_series(1, 5) e cross join admin;

drop table a, i, t, admin, size;
analyze;
