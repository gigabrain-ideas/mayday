-- No query and no delete check uses these indexes, and each save had to write them. Alerts, incidents and users are never deleted.
-- A deploy that cannot get a lock in 5 s fails and starts again. The table of the alert intake comes last, so its lock is the shortest.
set local lock_timeout = '5s';
drop index incident_labels_value;
drop index runs_alert;
drop index escalation_page_users_user;
drop index escalation_targets_user;
drop index schedule_participants_user;
drop index team_groups_key;
-- A policy delete looks at escalations of each status, so this index on the active ones never served it.
drop index escalations_policy;
drop index alert_labels_value;
