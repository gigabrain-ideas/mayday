-- Runbooks belong to teams. An incident keeps its resolution notes, and the history keeps the entries of the runbooks it had.
drop table incident_runbooks;

-- The runbook of the alert rule, from the runbook_url annotation.
alter table alerts add column runbook_url text;

-- Alert definitions map signals to teams and set the labels that make one alert.
create table alert_definitions (
    id uuid primary key, name text not null, source text not null, created_at timestamptz not null, updated_at timestamptz not null, version bigint not null);

create table alert_definition_teams (
    definition_id uuid not null references alert_definitions on delete cascade, team_id uuid not null references teams on delete restrict,
    ordinal int not null, primary key (definition_id, team_id));
create index alert_definition_teams_team on alert_definition_teams (team_id);

create table alert_definition_labels (
    definition_id uuid not null references alert_definitions on delete cascade, key text not null, value text not null, primary key (definition_id, key));

create table alert_definition_group_by (
    definition_id uuid not null references alert_definitions on delete cascade, ordinal int not null, label text not null, primary key (definition_id, ordinal));

-- A runbook text needs an admin of the proposing team and a member of the team that last amended it.
alter table runbooks
    add column proposed_by_team uuid references teams on delete restrict,
    add column amended_by_team uuid references teams on delete restrict,
    add column proposer_approved_by uuid references users on delete restrict,
    add column proposer_approved_at timestamptz,
    add column amender_approved_by uuid references users on delete restrict,
    add column amender_approved_at timestamptz;
update runbooks r set amended_by_team = (select t.team_id from runbook_teams t where t.runbook_id = r.id order by t.ordinal limit 1) where r.status <> 'DRAFT';
