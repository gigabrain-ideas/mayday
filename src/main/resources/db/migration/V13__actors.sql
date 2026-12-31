-- Each actor is one row, and each place that says who did something keeps one reference. Before, each place had six columns.
set local lock_timeout = '5s';
create table actors (
    id uuid primary key, kind text not null, user_id uuid references users on delete restrict, agent_id uuid references agents on delete restrict,
    ref text, name text, on_behalf_of uuid references users on delete restrict,
    check (actor_valid(kind, user_id, agent_id, ref, name)));

-- The id of an actor comes from its values, so the same actor always has the same row. Adds the row when it is new.
create function actor_id(kind text, user_id uuid, agent_id uuid, ref text, name text, on_behalf_of uuid) returns uuid language sql as $$
    insert into actors select md5(jsonb_build_array($1, $2, $3, $4, $5, $6)::text)::uuid, $1, $2, $3, $4, $5, $6 on conflict (id) do nothing;
    select md5(jsonb_build_array($1, $2, $3, $4, $5, $6)::text)::uuid;
$$;

do $$
declare
    place record;
    old text;
begin
    for place in select * from (values
        ('settings', 'updated_by', true), ('change_requests', 'requested_by', true), ('change_requests', 'decided_by', false),
        ('runbooks', 'approved_by', false), ('runbooks', 'revoked_by', false), ('runbooks', 'created_by', true),
        ('incidents', 'created_by', true), ('postmortems', 'updated_by', false), ('activity', 'actor', true),
        ('alerts', 'acknowledged_by', false), ('alerts', 'resolved_by', false),
        ('agent_runs', 'requested_by', true), ('agent_runs', 'approved_by', false)) p (tab, col, required)
    loop
        old := replace('@_kind, @_user_id, @_agent_id, @_ref, @_name, @_on_behalf_of', '@', place.col);
        execute format('alter table %I add column %I uuid', place.tab, place.col);
        -- One call for each actor, then one update for all rows.
        execute format('create temp table moved on commit drop as select a.*, actor_id(%1$s) as id from (select distinct %1$s from %2$I where %3$I is not null) a',
            old, place.tab, place.col || '_kind');
        execute format('update %1$I t set %2$I = m.id from moved m where (%3$s) is not distinct from (%4$s)',
            place.tab, place.col, 't.' || replace(old, ', ', ', t.'), 'm.' || replace(old, ', ', ', m.'));
        drop table moved;
        execute format('alter table %I add foreign key (%I) references actors on delete restrict', place.tab, place.col);
        if place.required then execute format('alter table %I alter column %I set not null', place.tab, place.col); end if;
        execute format('alter table %I drop column %s', place.tab, replace(old, ', ', ', drop column '));
    end loop;
end $$;
