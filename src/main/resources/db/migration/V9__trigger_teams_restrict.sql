-- An agent trigger without teams fires for all teams. A deleted team must not widen the triggers that are limited to it.
alter table agent_trigger_teams drop constraint agent_trigger_teams_team_id_fkey;
alter table agent_trigger_teams add foreign key (team_id) references teams on delete restrict;
