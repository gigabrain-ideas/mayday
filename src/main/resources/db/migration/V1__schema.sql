create table projects (id text primary key, doc jsonb not null);
create table teams (id text primary key, doc jsonb not null);
create table settings (id text primary key, doc jsonb not null);
create table change_requests (id text primary key, doc jsonb not null);
create table agents (id text primary key, doc jsonb not null);
create table mcp_servers (id text primary key, doc jsonb not null);
create table config (id text primary key, doc jsonb not null);
create table directory_groups (id text primary key, doc jsonb not null);

create table users (id text primary key, email text unique not null, external_id text unique, doc jsonb not null);
create index users_teams on users using gin ((doc->'teams'));
create index users_idp_groups on users using gin ((doc->'idpGroups'));
create index users_scim_groups on users using gin ((doc->'scimGroups'));
create index users_scim_external on users ((doc->>'scimExternalId'));

create table tokens (id text primary key, hash text unique not null, owner_kind text not null, owner_id text not null, doc jsonb not null);
create index tokens_owner on tokens (owner_kind, owner_id);

create sequence incident_number;
create table incidents (
    id text primary key, number bigint unique not null, status text not null, severity text not null,
    team_ids text[] not null, reported_at timestamptz not null, search text not null, version bigint not null, doc jsonb not null);
create index incidents_teams on incidents using gin (team_ids);
create index incidents_reported on incidents (reported_at);
create index incidents_status on incidents (status, number desc);

create table timeline (id text primary key, incident_id text not null, at timestamptz not null, doc jsonb not null);
create index timeline_incident on timeline (incident_id, at);

create table alerts (
    id text primary key, fingerprint text not null, status text not null, severity text not null, team_id text not null,
    first_seen_at timestamptz not null, search text not null, version bigint not null, doc jsonb not null);
create index alerts_team_fp on alerts (team_id, fingerprint, first_seen_at desc);
create index alerts_order on alerts (first_seen_at desc, id desc);
create index alerts_team on alerts (team_id, first_seen_at desc);
create index alerts_status on alerts (status, team_id);
-- At most one open alert per team and fingerprint, so concurrent signals cannot open two.
create unique index alerts_open_fp on alerts (team_id, fingerprint) where status <> 'RESOLVED';

create table agent_runs (
    id text primary key, agent_id text not null, subject_id text not null, status text not null,
    created_at timestamptz not null, version bigint not null, doc jsonb not null);
create index runs_subject on agent_runs (subject_id);
create index runs_queue on agent_runs (agent_id, status, created_at);
create index runs_recent on agent_runs (created_at desc);

create table schedules (id text primary key, team_id text not null, version bigint not null, doc jsonb not null);
create index schedules_team on schedules (team_id);

create table schedule_overrides (
    id text primary key, schedule_id text not null, team_id text not null, user_id text not null,
    starts_at timestamptz not null, ends_at timestamptz not null, created_at timestamptz not null, doc jsonb not null);
create index overrides_schedule on schedule_overrides (schedule_id, ends_at);
create index overrides_user on schedule_overrides (team_id, user_id, ends_at);

create table escalation_policies (id text primary key, team_id text not null, version bigint not null, doc jsonb not null);
create index escalation_policies_team on escalation_policies (team_id);

create table runbooks (id text primary key, team_id text not null, version bigint not null, doc jsonb not null);
create index runbooks_team on runbooks (team_id);

create table escalations (
    id text primary key, policy_id text not null, status text not null, next_at timestamptz, version bigint not null, doc jsonb not null);
create index escalations_due on escalations (next_at) where status = 'ACTIVE';
create index escalations_policy on escalations (policy_id) where status = 'ACTIVE';
