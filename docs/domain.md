# Domain model

The first principles of the Mayday domain. Each section is a brief: the code of a section can be deleted and written again from it.

## Organization

An organization has teams and projects. A team works on many projects, and many teams work on one project. Alerts and incidents carry no project.

A **member** is a person or an agent in a team. `Member` is an abstract class; the subclass is the role:

- `Responder`: responds to the alerts and incidents of the team and covers schedule periods.
- `TeamLead`: the team admin. The lead manages the team members, the team settings and the team schedules. Otherwise the lead has the rights of a responder.

Positive cases:

- A team lead adds a person or an agent to the team, promotes a member to lead, or removes a member.
- An agent that is a team lead manages its team with its own identity.
- Identity provider groups (the groups claim at sign-in, or SCIM) keep the people of a linked team up to date.

Negative cases:

- A responder cannot change the members of the team.
- A team lead cannot change the members of another team.
- A manual change cannot add or remove a person in a team whose membership the identity provider owns.

**Sign-in.** Spring Security verifies the access token. Mayday builds the principal straight from the `Jwt`: a person (found or created by the `iss|sub` subject), an agent (its OAuth client), an integration (client credentials with only the alert scope) or an agent run (a token that Mayday exchanged).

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
- A lead of only one of the teams cannot change a shared schedule.
- A runbook of other teams does not cover the alert.

## History and audit

Each alert and each incident has a history: a list of `ActivityEntry` items, oldest first. An entry has the subject (alert or incident), the time, the kind, the actor (a person, an agent, an integration or Mayday) and, for an agent that acts for a person, that person. History is never changed or deleted. The incident timeline is the incident history.

Mayday records the changes it makes: alert created, firing again, acknowledged, resolved, raised to a person; incident declared, status, severity, fields, postmortem; agent started (by a person or automatically) and runbook opened by an agent.

Callers report what Mayday cannot see, with `History.report` or the `report_activity` tool: a note, runbook opened, runbook step run, tool call, code run, analysis, or a web interface action.

Each history entry also goes to the organization audit log (category `ALERT` or `INCIDENT`, action `alert.acknowledged`, `incident.status` and so on), with the teams of the subject. The audit log also records the members, agents, tokens, settings and every API call.

Positive cases:

- A person acknowledges an alert. The history shows the person and the time, and the audit log has `alert.acknowledged`.
- An agent that acts for a person reports a tool call and its analysis. The history shows the agent and the person.
- A viewer reads the history of an alert or an incident.

Negative cases:

- A caller cannot report a kind that Mayday records (status, acknowledged, resolution and so on).
- A viewer cannot add to a history.
- An entry for an alert or incident that does not exist is refused.
