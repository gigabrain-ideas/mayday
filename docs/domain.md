# Domain model

The first principles of the Mayday domain. Each section is a brief: the code of a section can be deleted and written again from it.

## Organization

An organization has teams and projects. A team works on many projects, and many teams work on one project. Alerts and incidents carry no project.

Each team has an **alert label**, for example `sre`. Monitoring systems put it in the `team` label of an alert. Alert intake is the only use case that finds a team by its alert label. Every other use case names a team by its id. A new team gets an alert label from its name; two teams cannot have the same alert label.

A **member** is a person or an agent in a team. `Member` is an abstract class; the subclass is the role:

- `Responder`: responds to the alerts and incidents of the team and covers schedule periods.
- `TeamLead`: the team admin. The lead manages the team members, the team settings and the team schedules. Otherwise the lead has the rights of a responder.

Positive cases:

- A team lead adds a person or an agent to the team, promotes a member to lead, or removes a member.
- An agent that is a team lead manages its team with its own identity.
- An administrator creates, changes and deletes projects and teams, and links identity provider groups to a team. The team and its groups are saved together.
- Identity provider groups (the groups claim at sign-in, or SCIM) keep the people of a linked team up to date.

Negative cases:

- A responder cannot change the members of the team.
- A team lead cannot change the members of another team.
- A person who is not an administrator cannot change projects or teams.
- A project that has teams cannot be deleted.
- A manual change cannot add or remove a person in a team whose membership the identity provider owns.

**Sign-in.** Spring Security verifies the access token. Mayday builds the principal straight from the `Jwt`: a person (found or created by the `iss|sub` subject), an agent (its OAuth client), an integration (client credentials with only the alert scope) or an agent run (a token that Mayday exchanged).

A person who opens the web interface and has a session at the identity provider is signed in with no click (OIDC `prompt=none`). Mayday asks once, when the page opens. After the sign-in, the person gets the page that they opened.

- Positive: a responder opens an alert link in a new tab and sees the alert. A responder watches one page for hours, longer than an access token lives, and still sees the updates of others.
- Negative: a person with no session sees the sign-in page with no error, and gets to the link after the sign-in. A person who signs out stays signed out in that tab until they click "Sign in". A new tab uses the session at the identity provider, if the provider keeps it after the sign-out. When the session ends while a person works, Mayday shows the sign-in page and does not redirect.

## Provisioning from the identity provider

A SCIM client creates, changes and deactivates users and groups through the `Provisioning` port. The SCIM adapter only parses: it knows the SCIM names and paths, and it turns a request into a `ProvisionedUser`, a list of `GroupEdit` steps, a `UserFilter` or a `GroupFilter`. The rules are in the domain:

- Each use case needs a token with the SCIM scope of an administrator.
- The account email is the userName when it is an email address, or else the primary email.
- Two users cannot have the same email, the same sign-in subject or the same SCIM externalId.
- The steps of a group change apply in their order. Mayday checks all steps before it saves the first one.
- A group change adds and removes only the people that it names. Only a replacement of the members removes other people.
- Mayday saves the groups of a person and the team roles that they give in one step. After a failure, the identity provider can repeat the request.
- A deleted user stays, disabled and with no SCIM groups, for the history of incidents.
- The audit log records `user.created` and `user.updated`, as for a change by an administrator. A new SCIM externalId is also a change in `user.updated`.

Positive cases:

- One PATCH renames a group, adds a person and removes a person. The team of the group follows.
- An empty member list on a replace operation empties the group.

Negative cases:

- A group change with an unknown member, an empty name or the key of another group is refused, and the group does not change.
- A remove operation with no path gets `noTarget`. An unknown operation or members in a wrong shape get `invalidValue`.
- A PATCH that removes `active`, or gives it no value, does not enable a disabled user.
- A PATCH of only the work email does not change the account email: the stored userName is an email address and wins.

## Teams of alerts, runbooks and schedules

An alert, a runbook and a schedule belong to one or more teams. An incident already has many teams.

- **Alert.** The signal names a team and, optionally, more teams. The set of teams and the fingerprint identify an open alert: a signal for the same teams in another order counts on the same alert. A signal for one of the teams only is a different alert. Each team sees the alert in its lists and reports. Escalation uses the default policy of the first team that has one.
- **Runbook.** An approved runbook covers the alerts of each of its teams. A lead of one of its teams changes it.
- **Schedule.** The members of each team can be participants. A change to the schedule needs a lead of each team or an organization admin. An override needs a lead of one of the teams, or the person who covers.

Positive cases:

- Checkout and SRE own a queue-lag alert together. Both teams see it, and one acknowledgement covers both.
- One runbook for disk alerts covers the alerts of Checkout and SRE.
- A shared night rotation serves Checkout and SRE, and people of both teams are in it.

Negative cases:

- A signal with no team is invalid.
- A signal with an alert label that no team has is refused.
- A lead of only one of the teams cannot change a shared schedule.
- A runbook of other teams does not cover the alert.

## History and audit

Each alert and each incident has a history: a list of `ActivityEntry` items, oldest first. An entry has the subject (alert or incident), the time, the kind, the actor (a person, an agent, an integration or Mayday) and, for an agent that acts for a person, that person. History is never changed or deleted. The incident timeline is the incident history.

Mayday records the changes it makes: alert created, firing again, acknowledged, resolved, raised to a person; incident declared, status, severity, fields, postmortem; agent started (by a person or automatically) and runbook opened by an agent.

Callers report what Mayday cannot see, with `History.report` or the `report_activity` tool: a note, runbook opened, runbook step run, tool call, code run, analysis, or a web interface action. A timeline entry on an incident follows the same rules: the text is required, text and data have at most 20,000 characters, and an entry dated in the future gets the time it arrives.

Each history entry also goes to the organization audit log (category `ALERT` or `INCIDENT`, action `alert.acknowledged`, `incident.status` and so on), with the teams of the subject. The audit log also records the members, agents, tokens, settings and every API call.

Positive cases:

- A person acknowledges an alert. The history shows the person and the time, and the audit log has `alert.acknowledged`.
- An agent that acts for a person reports a tool call and its analysis. The history shows the agent and the person.
- A viewer reads the history of an alert or an incident.

Negative cases:

- A caller cannot report a kind that Mayday records (status, acknowledged, resolution and so on).
- A viewer cannot add to a history.
- An entry for an alert or incident that does not exist is refused.

## Incidents

An incident has a key, for example `INC-42`: the prefix setting of the organization at declaration time and a number that is never used again. People and agents name an incident by its key, its number or its id. The lookup ignores the prefix, so an old key works after the setting changes. A prefix is 1 to 16 letters or digits.

The incident commander is a user. A postmortem starts as a draft. A new text replaces the current text. It keeps the current status when the caller names no status, and it keeps the finished state of an action item with the same text and owner when the caller does not say whether the item is done. An action item with a new owner keeps its state when no other item has the same text.

The filter for open incidents (investigating, identified, monitoring) and a status filter work together: an incident must match both. A report with no period covers the last 30 days.

Positive cases:

- An administrator changes the prefix from `INC` to `OPS`. `INC-1` and `OPS-1` name the same incident.
- An agent corrects the summary of a published postmortem. The postmortem stays published, and its finished actions stay finished.

Negative cases:

- A prefix with a hyphen, or with 17 characters, is refused.
- An incident with a commander who is not a user is refused.

## Alert intake, alert definitions and runbook links

Monitoring systems send alerts to typed webhooks:

- `POST /api/v1/integrations/alertmanager`: the Prometheus Alertmanager webhook body.
- `POST /api/v1/integrations/grafana`: the Grafana alerting webhook body. The panel link (or the dashboard link) is the source link. When the alert has no description, `valueString` is the description.
- `POST /api/v1/integrations/loki/api/v2/alerts`: the Alertmanager API v2 for the Loki ruler. Set the ruler `alertmanager_url` to `/api/v1/integrations/loki`. An end time in the past resolves the alert.

The team comes from `?team=`, the `team` label or an alert definition, in this order. `?team=` and the `team` label hold the alert label of a team. An empty `?team=` counts as absent. An alert with no source has the source `api`. An alert with no severity, or with a `severity` label that Mayday does not know, is SEV3. An unknown alert label is refused (`not_found`) with the label in the message. The `runbook_url` annotation becomes the runbook link of the alert. Mayday keeps only `http` and `https` links. When a person opens the link, the alert history gets a "runbook opened" entry.

A repeated signal can raise the severity of an alert, and it never lowers it. The first signal that brings the alert to the severity of a policy or an agent trigger does the same work as a new alert of that severity: it pages the team and starts the agent. The next signals only count. An alert that a person acknowledged pages nobody and starts no agent.

Each signal of a severe alert that has no incident opens one. The incident and its link to the alert are one save, so an alert opens one incident at most, also when many signals arrive at once. If the save fails, Mayday pages the team, answers with an error, and the next signal opens the incident. A severe alert from the built-in agent that works without a person opens no incident; the next signal from a monitoring system does.

An `AlertDefinition` describes one type of alert:

- A source (empty takes every source) and labels that must all be equal select the signals.
- Teams own the signals that name no team.
- `groupBy` labels set the dedup scope: signals with equal values of these labels are one alert. An empty `groupBy` keeps the fingerprint of the signal.
- The most specific definition (source and labels) takes a signal. With equal specificity, the oldest one.
- The team leads of each team of a definition create, change and delete it. Each change goes to the audit log.

Positive cases:

- The Loki ruler sends `DiskFull` with no team. The definition for `job=disk` gives it to `checkout` and groups by `host`. Two pods on host `db-1` make one alert with count 2.
- Grafana sends an alert with `runbook_url`. The alert page shows a "Runbook" button, and a click adds "runbook opened" to the history.

Negative cases:

- A signal with no team and no matching definition is refused.
- A `javascript:` runbook link is dropped.
- A member, or the lead of one team of a two-team definition, cannot change the definition.
- A definition with no source and no labels is refused.

## Runbook approval by two teams

A runbook text needs two approvals before agents follow it:

- An admin of the proposing team. The proposing team is a runbook team that the author belongs to. If the author names no team, it is the first runbook team of the author. For a change of an approved runbook, it is the first runbook team that the author leads.
- A member of the team that proposed the last approved text. A new runbook has no such team.

One person who is both gives both approvals. When the text is approved, the proposing team becomes the team that amended it last. A change of an approved runbook needs an admin of the proposing team and makes it a draft again. Only a person approves.

The incident has no runbook of its own. "Draft runbook" on an incident starts an agent that writes a team runbook draft from the resolution notes.

Positive cases:

- The SRE lead proposes a change of a runbook that Checkout amended last. The SRE lead approves for SRE, a Checkout member approves for Checkout, and the runbook is approved again.
- A Checkout lead writes and approves a new Checkout runbook alone.

Negative cases:

- The SRE lead cannot give the Checkout approval.
- A member cannot propose a text for a team that they are not in.
- An agent, or an agent that acts for a person, cannot approve.

## What a caller can do

The service that enforces a rule also answers what the caller can do: `Identity`, `OnCallSchedules`, `Runbooks` and `Policy` have a `permissions` function. One rule gives the answer and the refusal. The web interface shows its buttons from the answer.

- **Organization**: change data (member or administrator, with a write token), administer.
- **Team**: manage members, manage on-call (create schedules, change escalation policies).
- **Schedule**: manage (a lead of every team), cover in person (a member), put another person on call (a lead of one team). An override: remove.
- **Runbook**: edit, approve, revoke, in its current state.
- **Setting at one level**: edit, reset, request a change (a member or administrator, with a write token). A value below a minimum of a higher level stays editable. A value below a lock does not. Only an administrator changes a value that an administrator enforced at this level.

The list of runbooks also says whether agents follow them alone, and which level above the team keeps that off.

Positive cases:

- A lead of Checkout opens a schedule of Checkout and SRE. The lead adds an override and sees no button to edit the schedule.
- The organization sets a minimum. The team lead still edits the setting and saves a stricter value.

Negative cases:

- A person with a read-only token sees no button that changes data.
- A viewer who is a team lead does not manage the schedules of the team.

## Schedules, rotations and escalation in on-call

On-call owns schedules, overrides, escalation policies, escalations and pages. Alerting starts an escalation through the `AlertLifecycle` events. Escalation asks on-call who is on call.

A schedule has a time zone and up to 10 rotations. A rotation has:

- A first handoff and a period of 1 to 744 hours, 1 to 365 days or 1 to 52 weeks. Period k starts at the first handoff + k periods, local time. A handoff at 09:00 stays at 09:00 across a daylight saving change.
- Participants in order. Each participant is a member of a schedule team. A participant is in a rotation one time only.
- Up to 12 daily windows, for example 09:00–17:00. A window that ends at or before its start ends on the next day. No windows means all day.

Mayday resolves a schedule into `SchedulePeriod` items: rotations in order, then overrides in creation order. A later rotation wins where its windows overlap an earlier rotation. An override wins over all rotations. Each period has the person (or nobody), the rotation index or the override id. Adjacent equal periods merge.

```mermaid
flowchart LR
  R0[Rotation 0: all day] --> P[SchedulePeriod items]
  R1[Rotation 1: 20:00–08:00] --> P
  O[Overrides by creation] --> P
  P --> N[Who is on call now]
  N --> E[Escalation level]
```

A page is not lost when Mayday cannot start the escalation of an alert. Mayday tries again at once while the database is busy for a moment. After that, each escalation tick looks for alerts that started to fire 30 seconds to 1 hour ago and have no escalation since then, and it starts the escalation at level 1. The log records each late start. The tick pages nobody for an alert that a person took, an alert below the paging severity, or an alert that is older than the last change of the escalation policy. A raise to a person by an agent, for an alert below the paging severity, has only the immediate tries.

A person who leaves a team leaves every rotation of the schedules of that team. Their future overrides end. A concurrent edit of the schedule does not keep them on call: Mayday reads the schedule again and decides again. If the schedule then has another team of that person, the person and their overrides stay. Mayday also repeats the change when the database is busy for a moment. If one schedule or override cannot be saved, the log records it, the other schedules and overrides still change, and the person still leaves the team.

An override belongs to its schedule. When the schedule moves to other teams, the leads of those teams control its overrides. A schedule that an escalation policy pages cannot be deleted, and a refused delete keeps its overrides.

Positive cases:

- A day rotation covers all day. A night rotation with the window 20:00–08:00 takes over at night.
- Business hours 09:00–12:00 and 13:00–17:00 leave lunch and the night without a person. An override fills the gap.
- A rotation with 8-hour periods hands off three times each day.
- An existing schedule keeps its first handoff, period and participants as one rotation.

Negative cases:

- A window with the same start and end is refused.
- A participant who is not a member of a schedule team is refused.
- More than 10 rotations or more than 12 windows in a rotation are refused.
- A period length of 0 is refused.
- A request for the periods of more than 93 days is refused.

## Mayday in a chat

The `chat` context turns the words and buttons of a chat into the use cases of alerting and incidents. `ChatCommands` knows no chat product. Slack and Microsoft Teams are its adapters: each one checks the sender, finds the Mayday account, and shows the answer. `ChatWork` runs the use case after the chat product got its HTTP answer, and writes the audit record. On-call sends the pages through the `Pager` port, and each configured channel gets every page. Set-up and access: [slack.md](slack.md) and [msteams.md](msteams.md).

Commands: `declare <severity> <team> <title>`, `ack <alert>`, `resolve <alert> <note>`. The team is the alert label of a team. The alert is its id or its link.

Positive cases:

- The person on call gets a page in the chat, presses Acknowledge, and the message shows who took the alert.
- A person declares an incident from the chat and gets its link.
- One channel or one person does not get a page. The others do, and the page is marked as failed.

Negative cases:

- A viewer presses Acknowledge. The alert keeps firing and the viewer gets the reason.
- A person of another organization, with no confirmed email or with no Mayday account, cannot act.
- A request with a wrong signature, or more than 5 minutes old, is refused.
- A command that is not complete changes nothing and shows an example.
- The chat gives no administration, also to an administrator.

## Fewer contexts: agents, incidents and one page type

Three small parts had no rules of their own. They join the context that uses them:

- LLM settings, the budget pause and MCP servers are part of agents (`mayday.agents`). Only agent runs use them.
- Reports (MTTA, MTTR, alert counts, team and day statistics) are part of incidents (`mayday.incidents`). A report reads incidents and their alerts through `ReportSource`.
- `Page` is the one list page type. It has `nextCursor` for keyset paging and `total` for offset paging. SCIM lists use `total`.

The API, the stored data and the access rules stay the same.

Positive cases:

- An admin changes the LLM settings, and the next agent run uses them.
- A lead opens the report of the team and sees MTTA and MTTR.
- A SCIM client reads users page by page and gets `totalResults`.

Negative cases:

- A member cannot change the LLM settings or the MCP servers.
- A SCIM list with no total from the store reports the number of items on the page.

## Alert rules proposed by an agent

An incident that no alert announced shows a missing alert rule. "Propose alert rule" on the resolution tab starts an agent run with the action `ALERT_RULE`:

1. The agent reads the cause in the resolution notes, the postmortem and the timeline.
2. It finds the repository with the alert rules (Prometheus, Grafana or Loki ruler files) with the repository tools that it has.
3. It finds the runbook of the team with `list_runbooks`, or writes a draft with `draft_runbook`.
4. It writes one rule in the format of the rules near it, with the label `team` and the annotation `runbook_url`.
5. It opens a pull request on a new branch. A person reviews and merges it.

The organization decides what the agent can do. The tools are the Mayday tools that the role of the agent allows and the tools of the MCP servers that an admin adds, each limited by its allowlist. The action runs only for an agent that has the action, and a run on behalf of a person has only the rights of that person. A runbook link has the form `<public URL>/runbooks/<id>`. It opens the runbook in the runbooks of its team. When Alertmanager or Grafana sends the alert, Mayday takes `runbook_url` from the annotation.

Positive cases:

- After INC-47, the agent opens a pull request that adds `CheckoutDbPoolFull` to `rules/checkout.yaml` with the link to the Checkout runbook.
- The Checkout team has no runbook for the cause. The agent writes a draft first and links it.

Negative cases:

- The organization grants no repository tool: the agent opens no pull request and says why.
- The agent calls a tool outside the grant, for example a merge: the call fails as an unknown tool.
- A viewer cannot start the run.
- The notes do not show the cause: the agent names the missing signal and opens no pull request.
