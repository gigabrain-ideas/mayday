-- A schedule has rotations. Each rotation has its start, period, participants and daily windows. Escalation moves into on-call.
create table schedule_rotations (
    schedule_id uuid not null references schedules on delete cascade, ordinal int not null, name text not null,
    starts_at timestamptz not null, period_length int not null, period_unit text not null, primary key (schedule_id, ordinal));

insert into schedule_rotations (schedule_id, ordinal, name, starts_at, period_length, period_unit)
    select id, 0, '', rotation_start, shift_length, shift_unit from schedules;

alter table schedule_participants add column rotation int not null default 0;
alter table schedule_participants alter column rotation drop default;
alter table schedule_participants drop constraint schedule_participants_pkey;
alter table schedule_participants drop constraint schedule_participants_schedule_id_fkey;
alter table schedule_participants add primary key (schedule_id, rotation, ordinal);
alter table schedule_participants add foreign key (schedule_id, rotation) references schedule_rotations (schedule_id, ordinal) on delete cascade;

create table schedule_rotation_windows (
    schedule_id uuid not null, rotation int not null, ordinal int not null,
    start_minute int not null check (start_minute between 0 and 1439), end_minute int not null check (end_minute between 0 and 1439),
    primary key (schedule_id, rotation, ordinal),
    foreign key (schedule_id, rotation) references schedule_rotations (schedule_id, ordinal) on delete cascade);

alter table schedules drop column rotation_start, drop column shift_length, drop column shift_unit;
