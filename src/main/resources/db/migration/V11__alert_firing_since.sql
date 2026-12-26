alter table alerts add column firing_since timestamptz;
create index alerts_firing_since on alerts (firing_since);
