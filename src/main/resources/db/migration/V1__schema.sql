-- Idempotent: databases created before Flyway are baselined at version 0 and run this script too.
create table if not exists projects (id text primary key, doc jsonb not null);
create table if not exists teams (id text primary key, doc jsonb not null);
create table if not exists settings (id text primary key, doc jsonb not null);
create table if not exists change_requests (id text primary key, doc jsonb not null);
create table if not exists agents (id text primary key, doc jsonb not null);
create table if not exists mcp_servers (id text primary key, doc jsonb not null);
create table if not exists config (id text primary key, doc jsonb not null);
create table if not exists directory_groups (id text primary key, doc jsonb not null);

create table if not exists users (id text primary key, email text unique not null, external_id text unique, doc jsonb not null);
create index if not exists users_teams on users using gin ((doc->'teams'));
create index if not exists users_idp_groups on users using gin ((doc->'idpGroups'));
create index if not exists users_scim_groups on users using gin ((doc->'scimGroups'));
create index if not exists users_scim_external on users ((doc->>'scimExternalId'));

create table if not exists tokens (id text primary key, hash text unique not null, owner_kind text not null, owner_id text not null, doc jsonb not null);
create index if not exists tokens_owner on tokens (owner_kind, owner_id);

create sequence if not exists incident_number;
create table if not exists incidents (
    id text primary key, number bigint unique not null, status text not null, severity text not null,
    team_ids text[] not null, reported_at timestamptz not null, search text not null, version bigint not null, doc jsonb not null);
create index if not exists incidents_teams on incidents using gin (team_ids);
create index if not exists incidents_reported on incidents (reported_at);
create index if not exists incidents_status on incidents (status, number desc);

create table if not exists timeline (id text primary key, incident_id text not null, at timestamptz not null, doc jsonb not null);
create index if not exists timeline_incident on timeline (incident_id, at);

create table if not exists alerts (
    id text primary key, fingerprint text not null, status text not null, severity text not null, team_id text not null,
    first_seen_at timestamptz not null, search text not null, version bigint not null, doc jsonb not null);
drop index if exists alerts_fp;
create index if not exists alerts_team_fp on alerts (team_id, fingerprint, first_seen_at desc);
create index if not exists alerts_order on alerts (first_seen_at desc, id desc);
create index if not exists alerts_team on alerts (team_id, first_seen_at desc);
create index if not exists alerts_status on alerts (status, team_id);
-- At most one open alert per team and fingerprint. Older data with duplicates keeps working without it.
do $$
begin
    create unique index if not exists alerts_open_fp on alerts (team_id, fingerprint) where status <> 'RESOLVED';
exception when unique_violation then
    raise warning 'Open alerts share a fingerprint, so concurrent signals can open duplicates. Resolve the duplicates (select team_id, fingerprint from alerts where status <> ''RESOLVED'' group by 1, 2 having count(*) > 1) and create the index alerts_open_fp.';
end $$;

create table if not exists agent_runs (
    id text primary key, agent_id text not null, subject_id text not null, status text not null,
    created_at timestamptz not null, version bigint not null, doc jsonb not null);
create index if not exists runs_subject on agent_runs (subject_id);
create index if not exists runs_queue on agent_runs (agent_id, status, created_at);
create index if not exists runs_recent on agent_runs (created_at desc);

create table if not exists schedules (id text primary key, team_id text not null, version bigint not null, doc jsonb not null);
create index if not exists schedules_team on schedules (team_id);

create table if not exists schedule_overrides (
    id text primary key, schedule_id text not null, team_id text not null, user_id text not null,
    starts_at timestamptz not null, ends_at timestamptz not null, created_at timestamptz not null, doc jsonb not null);
create index if not exists overrides_schedule on schedule_overrides (schedule_id, ends_at);
create index if not exists overrides_user on schedule_overrides (team_id, user_id, ends_at);

create table if not exists escalation_policies (id text primary key, team_id text not null, version bigint not null, doc jsonb not null);
create index if not exists escalation_policies_team on escalation_policies (team_id);

create table if not exists runbooks (id text primary key, team_id text not null, version bigint not null, doc jsonb not null);
create index if not exists runbooks_team on runbooks (team_id);

create table if not exists escalations (
    id text primary key, policy_id text not null, status text not null, next_at timestamptz, version bigint not null, doc jsonb not null);
create index if not exists escalations_due on escalations (next_at) where status = 'ACTIVE';
create index if not exists escalations_policy on escalations (policy_id) where status = 'ACTIVE';
