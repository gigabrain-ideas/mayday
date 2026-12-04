-- Alerts, runbooks and schedules belong to one or more teams.
create table alert_teams (
    alert_id uuid not null references alerts on delete cascade, team_id uuid not null references teams on delete restrict,
    ordinal int not null, primary key (alert_id, team_id));
create index alert_teams_team on alert_teams (team_id, alert_id);
insert into alert_teams (alert_id, team_id, ordinal) select id, team_id, 0 from alerts;

-- The sorted team ids: the dedup scope of an open alert.
alter table alerts add column team_key text;
update alerts set team_key = replace(team_id::text, '-', '');
alter table alerts alter column team_key set not null;
drop index alerts_open_fp;
drop index alerts_team_fp;
drop index alerts_team;
drop index alerts_status;
alter table alerts drop column team_id;
create unique index alerts_open_fp on alerts (team_key, fingerprint) where status <> 'RESOLVED';
create index alerts_team_fp on alerts (team_key, fingerprint, first_seen_at desc);
create index alerts_status on alerts (status);

create table runbook_teams (
    runbook_id uuid not null references runbooks on delete cascade, team_id uuid not null references teams on delete restrict,
    ordinal int not null, primary key (runbook_id, team_id));
create index runbook_teams_team on runbook_teams (team_id, runbook_id);
insert into runbook_teams (runbook_id, team_id, ordinal) select id, team_id, 0 from runbooks;
drop index runbooks_team;
alter table runbooks drop column team_id;

create table schedule_teams (
    schedule_id uuid not null references schedules on delete cascade, team_id uuid not null references teams on delete restrict,
    ordinal int not null, primary key (schedule_id, team_id));
create index schedule_teams_team on schedule_teams (team_id, schedule_id);
insert into schedule_teams (schedule_id, team_id, ordinal) select id, team_id, 0 from schedules;
drop index schedules_team;
alter table schedules drop column team_id;
