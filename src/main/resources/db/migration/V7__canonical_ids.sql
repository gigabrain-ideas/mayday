-- Domain ids are canonical uuid strings. The dedup scope keeps the sorted ids as text.
update alerts set team_key = regexp_replace(team_key, '([0-9a-f]{8})([0-9a-f]{4})([0-9a-f]{4})([0-9a-f]{4})([0-9a-f]{12})', '\1-\2-\3-\4-\5', 'g');
