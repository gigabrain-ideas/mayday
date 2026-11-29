-- The identity provider owns credentials: Mayday no longer stores API tokens.
drop table tokens;
create index agents_client on agents ((doc->>'clientId'));
create index runs_delegation on agent_runs ((doc->>'delegationId'));
