-- No query reads these indexes, and each save of an alert, an incident or a run had to write them.
-- Alerts are never deleted, so the reference from agent_runs.alert_id needs no index either.
drop index alert_labels_value;
drop index incident_labels_value;
drop index runs_alert;
