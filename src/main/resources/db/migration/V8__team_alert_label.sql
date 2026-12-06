alter table teams rename column slug to alert_label;
alter table projects drop column slug;
alter index teams_slug_key rename to teams_alert_label_key;
