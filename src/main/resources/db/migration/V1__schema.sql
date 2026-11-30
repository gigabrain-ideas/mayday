-- Normalized schema. Every id is a uuid. History (incidents, timeline, alerts, runs, escalations, change requests) is never deleted:
-- a reference from history to a user, agent, team, runbook or policy restricts the delete. Parts of one configuration cascade.
create extension if not exists pg_trgm;

-- An actor is a user, an agent (maybe on behalf of a user), the system or an integration. Only system and integration actors keep
-- their own id and name; users and agents are references.
create function actor_valid(kind text, user_id uuid, agent_id uuid, ref text, name text) returns boolean language sql immutable as $$
    select case kind
        when 'USER' then user_id is not null and agent_id is null and ref is null and name is null
        when 'AGENT' then agent_id is not null and user_id is null and ref is null and name is null
        when 'SYSTEM' then user_id is null and agent_id is null and ref is not null and name is not null
        when 'INTEGRATION' then user_id is null and agent_id is null and ref is not null and name is not null
        else kind is null and user_id is null and agent_id is null and ref is null and name is null
    end
$$;

create table projects (
    id uuid primary key, slug text not null unique, name text not null, description text not null, created_at timestamptz not null);

create table teams (
    id uuid primary key, slug text not null unique, name text not null, project_id uuid references projects on delete restrict,
    description text not null, created_at timestamptz not null);
create index teams_project on teams (project_id);

create table team_groups (
    team_id uuid not null references teams on delete cascade, role text not null check (role in ('MEMBER', 'OWNER')), group_key text not null,
    primary key (team_id, role, group_key));
create index team_groups_key on team_groups (group_key);

create table users (
    id uuid primary key, email text not null unique, name text not null, org_role text not null, external_id text unique,
    disabled boolean not null, created_at timestamptz not null, allow_agent_admin boolean not null, scim_external_id text unique);
create index users_agent_admin on users (id) where allow_agent_admin;
create index users_email_search on users using gin (email gin_trgm_ops);
create index users_name_search on users using gin (name gin_trgm_ops);

create table user_teams (
    user_id uuid not null references users on delete cascade, team_id uuid not null references teams on delete cascade, role text not null,
    primary key (user_id, team_id));
create index user_teams_team on user_teams (team_id);

create table user_project_admins (
    user_id uuid not null references users on delete cascade, project_id uuid not null references projects on delete cascade,
    primary key (user_id, project_id));
create index user_project_admins_project on user_project_admins (project_id);

create table user_groups (
    user_id uuid not null references users on delete cascade, source text not null check (source in ('IDP', 'SCIM')), group_key text not null,
    primary key (user_id, source, group_key));
create index user_groups_key on user_groups (group_key);

create table directory_groups (
    id uuid primary key, display_name text not null, external_id text, created_at timestamptz not null, updated_at timestamptz not null);

create table agents (
    id uuid primary key, name text not null, description text not null, kind text not null, delivery text not null, endpoint_url text,
    secret_sealed text not null, role text not null, enabled boolean not null, instructions text not null, client_id text unique,
    created_at timestamptz not null, updated_at timestamptz not null);

create table agent_actions (
    agent_id uuid not null references agents on delete cascade, action text not null, primary key (agent_id, action));

create table agent_triggers (
    agent_id uuid not null references agents on delete cascade, ordinal int not null, event text not null, min_severity text not null,
    action text not null, primary key (agent_id, ordinal));

create table agent_trigger_teams (
    agent_id uuid not null, ordinal int not null, position int not null, team_id uuid not null references teams on delete cascade,
    primary key (agent_id, ordinal, position), foreign key (agent_id, ordinal) references agent_triggers on delete cascade);
create index agent_trigger_teams_team on agent_trigger_teams (team_id);

create table settings (
    id bigint generated always as identity primary key, scope text not null,
    project_id uuid references projects on delete cascade, team_id uuid references teams on delete cascade, key text not null,
    value text not null, enforcement text not null, exception boolean not null,
    updated_by_kind text not null, updated_by_user_id uuid references users on delete restrict, updated_by_agent_id uuid references agents on delete restrict,
    updated_by_ref text, updated_by_name text, updated_by_on_behalf_of uuid references users on delete restrict, updated_at timestamptz not null,
    unique nulls not distinct (scope, project_id, team_id, key),
    check (case scope when 'ORG' then project_id is null and team_id is null when 'PROJECT' then project_id is not null and team_id is null
        when 'TEAM' then team_id is not null and project_id is null else false end),
    check (actor_valid(updated_by_kind, updated_by_user_id, updated_by_agent_id, updated_by_ref, updated_by_name)));

create table change_requests (
    id uuid primary key, scope text not null,
    project_id uuid references projects on delete restrict, team_id uuid references teams on delete restrict, key text not null,
    proposed_value text not null, reason text not null, status text not null,
    requested_by_kind text not null, requested_by_user_id uuid references users on delete restrict, requested_by_agent_id uuid references agents on delete restrict,
    requested_by_ref text, requested_by_name text, requested_by_on_behalf_of uuid references users on delete restrict, created_at timestamptz not null,
    decided_by_kind text, decided_by_user_id uuid references users on delete restrict, decided_by_agent_id uuid references agents on delete restrict,
    decided_by_ref text, decided_by_name text, decided_by_on_behalf_of uuid references users on delete restrict, decided_at timestamptz,
    decision_note text not null,
    check (case scope when 'ORG' then project_id is null and team_id is null when 'PROJECT' then project_id is not null and team_id is null
        when 'TEAM' then team_id is not null and project_id is null else false end),
    check (actor_valid(requested_by_kind, requested_by_user_id, requested_by_agent_id, requested_by_ref, requested_by_name)),
    check (actor_valid(decided_by_kind, decided_by_user_id, decided_by_agent_id, decided_by_ref, decided_by_name)));
create index change_requests_status on change_requests (status);

create table runbooks (
    id uuid primary key, team_id uuid not null references teams on delete restrict, title text not null, body text not null,
    match_source text not null, match_fingerprint text not null, status text not null,
    approved_by_kind text, approved_by_user_id uuid references users on delete restrict, approved_by_agent_id uuid references agents on delete restrict,
    approved_by_ref text, approved_by_name text, approved_by_on_behalf_of uuid references users on delete restrict, approved_at timestamptz,
    revoked_by_kind text, revoked_by_user_id uuid references users on delete restrict, revoked_by_agent_id uuid references agents on delete restrict,
    revoked_by_ref text, revoked_by_name text, revoked_by_on_behalf_of uuid references users on delete restrict, revoked_at timestamptz,
    created_by_kind text not null, created_by_user_id uuid references users on delete restrict, created_by_agent_id uuid references agents on delete restrict,
    created_by_ref text, created_by_name text, created_by_on_behalf_of uuid references users on delete restrict,
    created_at timestamptz not null, updated_at timestamptz not null, version bigint not null,
    check (actor_valid(approved_by_kind, approved_by_user_id, approved_by_agent_id, approved_by_ref, approved_by_name)),
    check (actor_valid(revoked_by_kind, revoked_by_user_id, revoked_by_agent_id, revoked_by_ref, revoked_by_name)),
    check (actor_valid(created_by_kind, created_by_user_id, created_by_agent_id, created_by_ref, created_by_name)));
create index runbooks_team on runbooks (team_id);

create table runbook_match_labels (
    runbook_id uuid not null references runbooks on delete cascade, key text not null, value text not null, primary key (runbook_id, key));

create table runbook_tools (
    runbook_id uuid not null references runbooks on delete cascade, ordinal int not null, tool text not null, primary key (runbook_id, ordinal));

-- The key of an incident is key_prefix-number. The prefix is the organization setting at declaration time.
create sequence incident_number;
create table incidents (
    id uuid primary key, key_prefix text not null, number bigint not null unique, title text not null, description text not null,
    severity text not null, status text not null, commander_id uuid references users on delete restrict,
    impact_started_at timestamptz, impact_ended_at timestamptz, discovered_at timestamptz, reported_at timestamptz not null,
    acknowledged_at timestamptz, resolved_at timestamptz, postmortem_required boolean not null, postmortem_due_at timestamptz,
    resolution_notes text not null,
    created_by_kind text not null, created_by_user_id uuid references users on delete restrict, created_by_agent_id uuid references agents on delete restrict,
    created_by_ref text, created_by_name text, created_by_on_behalf_of uuid references users on delete restrict,
    created_at timestamptz not null, updated_at timestamptz not null, version bigint not null,
    search text generated always as (lower(key_prefix || '-' || number || ' ' || title)) stored,
    check (actor_valid(created_by_kind, created_by_user_id, created_by_agent_id, created_by_ref, created_by_name)));
create index incidents_reported on incidents (reported_at);
create index incidents_status on incidents (status, number desc);
create index incidents_severity on incidents (severity, number desc);
create index incidents_search on incidents using gin (search gin_trgm_ops);

create table incident_teams (
    incident_id uuid not null references incidents on delete restrict, team_id uuid not null references teams on delete restrict,
    ordinal int not null, primary key (incident_id, team_id));
create index incident_teams_team on incident_teams (team_id, incident_id);

create table incident_labels (
    incident_id uuid not null references incidents on delete restrict, key text not null, value text not null, primary key (incident_id, key));
create index incident_labels_value on incident_labels (key, value);

create table postmortems (
    incident_id uuid primary key references incidents on delete restrict, status text not null, summary text not null, impact text not null,
    root_cause text not null, detection text not null, resolution text not null, lessons text not null,
    updated_by_kind text, updated_by_user_id uuid references users on delete restrict, updated_by_agent_id uuid references agents on delete restrict,
    updated_by_ref text, updated_by_name text, updated_by_on_behalf_of uuid references users on delete restrict, updated_at timestamptz,
    check (actor_valid(updated_by_kind, updated_by_user_id, updated_by_agent_id, updated_by_ref, updated_by_name)));

create table postmortem_action_items (
    incident_id uuid not null references postmortems on delete restrict, ordinal int not null, text text not null, owner text not null,
    done boolean not null, primary key (incident_id, ordinal));

create table incident_runbooks (
    incident_id uuid primary key references incidents on delete restrict, title text not null, body text not null,
    generated_by_kind text not null, generated_by_user_id uuid references users on delete restrict, generated_by_agent_id uuid references agents on delete restrict,
    generated_by_ref text, generated_by_name text, generated_by_on_behalf_of uuid references users on delete restrict, created_at timestamptz not null,
    check (actor_valid(generated_by_kind, generated_by_user_id, generated_by_agent_id, generated_by_ref, generated_by_name)));

create table timeline (
    id uuid primary key, incident_id uuid not null references incidents on delete restrict, at timestamptz not null, kind text not null,
    actor_kind text not null, actor_user_id uuid references users on delete restrict, actor_agent_id uuid references agents on delete restrict,
    actor_ref text, actor_name text, actor_on_behalf_of uuid references users on delete restrict, text text not null,
    check (actor_valid(actor_kind, actor_user_id, actor_agent_id, actor_ref, actor_name)));
create index timeline_incident on timeline (incident_id, at, id);

create table timeline_data (
    entry_id uuid not null references timeline on delete restrict, key text not null, value text not null, primary key (entry_id, key));

-- An alert belongs to at most one incident: the incident lists the alerts that point to it.
create table alerts (
    id uuid primary key, fingerprint text not null, source text not null, title text not null, description text not null,
    severity text not null, status text not null, team_id uuid not null references teams on delete restrict, external_url text,
    incident_id uuid references incidents on delete restrict, first_seen_at timestamptz not null, last_seen_at timestamptz not null,
    count bigint not null,
    acknowledged_by_kind text, acknowledged_by_user_id uuid references users on delete restrict, acknowledged_by_agent_id uuid references agents on delete restrict,
    acknowledged_by_ref text, acknowledged_by_name text, acknowledged_by_on_behalf_of uuid references users on delete restrict,
    resolved_at timestamptz,
    resolved_by_kind text, resolved_by_user_id uuid references users on delete restrict, resolved_by_agent_id uuid references agents on delete restrict,
    resolved_by_ref text, resolved_by_name text, resolved_by_on_behalf_of uuid references users on delete restrict,
    resolved_under_runbook uuid references runbooks on delete restrict, version bigint not null,
    check (actor_valid(acknowledged_by_kind, acknowledged_by_user_id, acknowledged_by_agent_id, acknowledged_by_ref, acknowledged_by_name)),
    check (actor_valid(resolved_by_kind, resolved_by_user_id, resolved_by_agent_id, resolved_by_ref, resolved_by_name)));
create index alerts_team_fp on alerts (team_id, fingerprint, first_seen_at desc);
create index alerts_order on alerts (first_seen_at desc, id desc);
create index alerts_team on alerts (team_id, first_seen_at desc);
create index alerts_status on alerts (status, team_id);
create index alerts_incident on alerts (incident_id, first_seen_at, id);
create index alerts_search on alerts using gin (title gin_trgm_ops);
-- At most one open alert per team and fingerprint, so concurrent signals cannot open two.
create unique index alerts_open_fp on alerts (team_id, fingerprint) where status <> 'RESOLVED';

create table alert_labels (
    alert_id uuid not null references alerts on delete restrict, key text not null, value text not null, primary key (alert_id, key));
create index alert_labels_value on alert_labels (key, value);

create table alert_updates (
    alert_id uuid not null references alerts on delete restrict, ordinal int not null, at timestamptz not null,
    actor_kind text not null, actor_user_id uuid references users on delete restrict, actor_agent_id uuid references agents on delete restrict,
    actor_ref text, actor_name text, actor_on_behalf_of uuid references users on delete restrict, text text not null,
    primary key (alert_id, ordinal),
    check (actor_valid(actor_kind, actor_user_id, actor_agent_id, actor_ref, actor_name)));

-- The subject of a run is one incident or one alert. The agent name, the subject label and the runbook title come from their rows.
create table agent_runs (
    id uuid primary key, agent_id uuid not null references agents on delete restrict, action text not null, subject_kind text not null,
    subject_incident_id uuid references incidents on delete restrict, subject_alert_id uuid references alerts on delete restrict,
    status text not null, trigger text not null,
    requested_by_kind text not null, requested_by_user_id uuid references users on delete restrict, requested_by_agent_id uuid references agents on delete restrict,
    requested_by_ref text, requested_by_name text, requested_by_on_behalf_of uuid references users on delete restrict,
    on_behalf_of uuid references users on delete restrict, prompt text not null, output text not null, error text not null,
    created_at timestamptz not null, started_at timestamptz, finished_at timestamptz, trace_id text not null, requires_approval boolean not null,
    approved_by_kind text, approved_by_user_id uuid references users on delete restrict, approved_by_agent_id uuid references agents on delete restrict,
    approved_by_ref text, approved_by_name text, approved_by_on_behalf_of uuid references users on delete restrict, approved_at timestamptz,
    alert_id uuid references alerts on delete restrict, runbook_id uuid references runbooks on delete restrict, raised_at timestamptz,
    delegation_id text unique, delegated_token_sealed text not null, version bigint not null,
    check (case subject_kind when 'INCIDENT' then subject_incident_id is not null and subject_alert_id is null
        when 'ALERT' then subject_alert_id is not null and subject_incident_id is null else false end),
    check (actor_valid(requested_by_kind, requested_by_user_id, requested_by_agent_id, requested_by_ref, requested_by_name)),
    check (actor_valid(approved_by_kind, approved_by_user_id, approved_by_agent_id, approved_by_ref, approved_by_name)));
create index runs_subject_incident on agent_runs (subject_incident_id);
create index runs_subject_alert on agent_runs (subject_alert_id);
create index runs_queue on agent_runs (agent_id, status, created_at);
create index runs_active on agent_runs (status) where status in ('QUEUED', 'DISPATCHED', 'RUNNING');
create index runs_recent on agent_runs (created_at desc);
create index runs_alert on agent_runs (alert_id);
create index runs_runbook on agent_runs (runbook_id);

create table mcp_servers (
    id uuid primary key, name text not null, url text not null, header_name text not null, credential_sealed text not null,
    enabled boolean not null, created_at timestamptz not null, use_agent_identity boolean not null);

create table mcp_server_tools (
    server_id uuid not null references mcp_servers on delete cascade, ordinal int not null, tool text not null, primary key (server_id, ordinal));

-- One row: the LLM settings of the organization.
create table llm_config (
    id boolean primary key default true check (id), provider text not null, model text not null, api_key_sealed text not null,
    base_url text not null, effort text not null, enabled boolean not null, auth_style text, credential text not null, token_url text not null,
    issuer text not null, grant_type text not null, client_auth text not null, client_id text not null, client_secret_sealed text not null,
    assertion_file text not null, token_file text not null, scope text not null);

create table llm_config_params (
    config_id boolean not null references llm_config on delete cascade, kind text not null check (kind in ('TOKEN', 'HEADER')),
    key text not null, value text not null, primary key (config_id, kind, key));

create table schedules (
    id uuid primary key, team_id uuid not null references teams on delete restrict, name text not null, time_zone text not null,
    rotation_start timestamptz not null, shift_length int not null, shift_unit text not null, description text not null,
    created_at timestamptz not null, updated_at timestamptz not null, version bigint not null);
create index schedules_team on schedules (team_id);

create table schedule_participants (
    schedule_id uuid not null references schedules on delete cascade, ordinal int not null, user_id uuid not null references users on delete restrict,
    primary key (schedule_id, ordinal));
create index schedule_participants_user on schedule_participants (user_id);

-- The team of an override is the team of its schedule.
create table schedule_overrides (
    id uuid primary key, schedule_id uuid not null references schedules on delete cascade, user_id uuid not null references users on delete restrict,
    starts_at timestamptz not null, ends_at timestamptz not null, reason text not null, created_by uuid not null references users on delete restrict,
    created_at timestamptz not null);
create index overrides_schedule on schedule_overrides (schedule_id, ends_at);
create index overrides_user on schedule_overrides (user_id, ends_at);

create table escalation_policies (
    id uuid primary key, team_id uuid not null references teams on delete restrict, name text not null, description text not null,
    repeat int not null, team_default boolean not null, created_at timestamptz not null, updated_at timestamptz not null, version bigint not null);
create index escalation_policies_team on escalation_policies (team_id);

create table escalation_levels (
    policy_id uuid not null references escalation_policies on delete cascade, ordinal int not null, delay_minutes int not null,
    primary key (policy_id, ordinal));

create table escalation_targets (
    policy_id uuid not null, level int not null, ordinal int not null,
    user_id uuid references users on delete restrict, schedule_id uuid references schedules on delete restrict,
    primary key (policy_id, level, ordinal), foreign key (policy_id, level) references escalation_levels on delete cascade,
    check ((user_id is null) <> (schedule_id is null)));
create index escalation_targets_user on escalation_targets (user_id);
create index escalation_targets_schedule on escalation_targets (schedule_id);

-- The escalation of one alert: its id is the alert id, its team is the team of its policy.
create table escalations (
    alert_id uuid primary key references alerts on delete restrict, policy_id uuid not null references escalation_policies on delete restrict,
    status text not null, level int not null, cycle int not null, next_at timestamptz, started_at timestamptz not null,
    updated_at timestamptz not null, version bigint not null);
create index escalations_due on escalations (next_at, alert_id) where status = 'ACTIVE';
create index escalations_policy on escalations (policy_id) where status = 'ACTIVE';

create table escalation_pages (
    alert_id uuid not null references escalations on delete restrict, ordinal int not null, at timestamptz not null, level int not null,
    cycle int not null, manual boolean not null, failed boolean not null, primary key (alert_id, ordinal));

create table escalation_page_users (
    alert_id uuid not null, page int not null, position int not null, user_id uuid not null references users on delete restrict,
    primary key (alert_id, page, position), foreign key (alert_id, page) references escalation_pages on delete restrict);
create index escalation_page_users_user on escalation_page_users (user_id);
