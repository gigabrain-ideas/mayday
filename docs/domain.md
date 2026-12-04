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
