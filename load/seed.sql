-- Historic volume: 30 days x 10K alerts/day (resolved) and 3,000 closed incidents with 5 timeline entries each.
-- Doc shapes copy the rows the app writes itself (see alerts/incidents written through the intake).
\timing on
create temp table t as select id, row_number() over (order by id) - 1 as n from teams;
create temp table admin as select id, doc->>'name' as name from users where email = 'admin@example.com';

insert into alerts (id, fingerprint, status, severity, team_id, first_seen_at, search, version, doc)
select id, fp, 'RESOLVED', sev, team, fs, lower(title), 2,
  jsonb_build_object('id', id, 'fingerprint', fp, 'source', 'prometheus', 'title', title, 'description', 'Synthetic history',
    'severity', sev, 'status', 'RESOLVED', 'teamId', team,
    'labels', jsonb_build_object('service', 'svc-' || (g % 50), 'region', 'eu-west-1'),
    'firstSeenAt', to_char(fs at time zone 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
    'lastSeenAt', to_char((fs + interval '7 min') at time zone 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
    'resolvedAt', to_char((fs + interval '20 min') at time zone 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
    'count', 1 + g % 5, 'updates', '[]'::jsonb, 'version', 2)
from (
  select g, md5('alert' || g) as id, md5('fp' || g) as fp,
    (array['SEV1','SEV2','SEV3','SEV3','SEV4','SEV4','SEV4','SEV5'])[1 + g % 8] as sev,
    (select id from t where n = g % 4) as team,
    now() - interval '30 days' + (g * interval '30 days' / 300000) as fs,
    'History alert ' || g || ' on svc-' || (g % 50) as title
  from generate_series(1, 298000) g
) s;

insert into incidents (id, number, status, severity, team_ids, reported_at, search, version, doc)
select id, num, 'CLOSED', sev, array[team], rep, lower(key || ' ' || title), 3,
  jsonb_build_object('id', id, 'key', key, 'number', num, 'title', title, 'description', 'Synthetic history incident.',
    'status', 'CLOSED', 'severity', sev, 'teamIds', jsonb_build_array(team), 'labels', jsonb_build_object('service', 'svc-' || (g % 50)),
    'alertIds', '[]'::jsonb, 'version', 3,
    'createdBy', jsonb_build_object('id', 'system', 'kind', 'SYSTEM', 'name', 'Mayday'),
    'createdAt', to_char(rep at time zone 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
    'updatedAt', to_char((rep + interval '3 hours') at time zone 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
    'reportedAt', to_char(rep at time zone 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
    'resolvedAt', to_char((rep + interval '2 hours') at time zone 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
    'postmortemRequired', false)
from (
  select g, md5('incident' || g) as id, nextval('incident_number') as num,
    (array['SEV1','SEV2','SEV2','SEV3','SEV3','SEV4'])[1 + g % 6] as sev,
    (select id from t where n = g % 4) as team,
    now() - interval '30 days' + (g * interval '29 days' / 3000) as rep,
    'History incident ' || g || ' degraded svc-' || (g % 50) as title
  from generate_series(1, 3000) g
) s
cross join lateral (select 'INC-' || s.num as key) k;

insert into timeline (id, incident_id, at, doc)
select md5(i.id || e), i.id, i.reported_at + e * interval '20 min',
  jsonb_build_object('id', md5(i.id || e), 'incidentId', i.id,
    'at', to_char((i.reported_at + e * interval '20 min') at time zone 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
    'kind', 'NOTE', 'actor', jsonb_build_object('id', a.id, 'kind', 'USER', 'name', a.name),
    'text', 'Synthetic timeline note ' || e || ' for ' || (i.doc->>'key'), 'data', '{}'::jsonb)
from incidents i cross join generate_series(1, 5) e cross join admin a
where i.id like '%' and i.doc->>'description' = 'Synthetic history incident.';

analyze;
select (select count(*) from alerts) alerts, (select count(*) from incidents) incidents, (select count(*) from timeline) timeline,
  pg_size_pretty(pg_database_size('mayday')) db_size;
