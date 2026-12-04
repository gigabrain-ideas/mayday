-- Agents are team members with a role, like people.
create table agent_teams (
    agent_id uuid not null references agents on delete cascade, team_id uuid not null references teams on delete cascade, role text not null,
    primary key (agent_id, team_id));
create index agent_teams_team on agent_teams (team_id);
