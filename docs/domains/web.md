# Web interface

Directory: `web/`. Stack: React, TypeScript, Vite, Tailwind CSS, shadcn-style components on Radix primitives, Lucide icons. The front-end image (nginx, Dockerfile target `frontend`, config in `web/nginx/`) serves the built files (`web/dist`), the page headers (CSP, frame and referrer rules) and `/config.json`.

## Back-end access

- The interface talks to the back end with gRPC-Web on the same origin (`/mayday.v1.<Service>/<Method>`). Envoy turns each call into native gRPC. See [api.md](../api.md#grpc-web).
- `npm run gen` generates typed clients from `../proto` into `src/gen` (buf). The Docker and Makefile builds run it, so `proto/` must be next to `web/`.
- A generic converter maps protobuf messages to the domain JSON shape and back: field names are the same, enum prefixes are removed (`SEVERITY_SEV1` → `SEV1`), timestamps become ISO-8601 strings. Pages use the domain types and do not know protobuf.
- Start: the interface loads `/config.json` (issuer, client ID, scope) from the front-end, signs in with Keycloak (OIDC with PKCE) and calls `AuthService.GetMe`. A 401 shows the sign-in. Any other error shows "Mayday is unavailable. Trying again…" and the interface tries again until the back-end answers.
- Authentication: the Keycloak access token in the `authorization` header of each call.
- Errors: the client reads `mayday-error-code` from the trailers and shows the status message.
- Tracing (`src/lib/telemetry.ts`): every page gives a trace (`page.load <route>`, then `page.view <route>`, child of the click that opened it); incident and alert pages add `mayday.incident.key` or `mayday.alert.id`. Clicks and form submits open root spans, and a live event opens a span below the server span that published it (`Event.traceparent`). Each gRPC-Web and HTTP call except the live stream records a CLIENT span below the open span and sends a `traceparent` header. Uncaught errors are spans too. Batches go to `POST /telemetry/v1/traces`; a 404 answer (tracing off) stops recording. See [observability.md](../observability.md#browser-traces).

## Design rules

From [PRODUCT.md](../../PRODUCT.md), then [Ztyle](https://izzardry.github.io/ztyle/#layout):

- Grayscale. Color signals importance only: red = error or critical, yellow = warning or needs attention, green = solved. Each color has a second signal (icon or label).
- One monospace font (JetBrains Mono, bundled), tabular numbers, no ligatures. Labels and buttons in uppercase with wide tracking.
- Dotted halftone background. Floating translucent sidebar and cards. Radii: full for actions, 2xl for panels, lg for inputs.
- One primary button per screen. Secondary actions are outline or ghost.
- No "are you sure?" dialogs. Deletes and revocations show an Undo toast for 5 seconds before they run. The action runs in the tab, so while one waits the browser asks before it closes or leaves the tab.
- Ease-out motion, 150 to 300 ms. Reduced motion is respected. Light and dark themes.
- Charts: severity is ordinal, so charts use one gray ramp (darkest = SEV1) with a legend and a hover tooltip.
- Professional and friendly text in ASD-STE100 style.

## Pages

| Route | Content |
|---|---|
| `/incidents` | Open or all, filters by severity and team, search, keyset "load more", "Declare incident" |
| `/incidents/:key` | Status, severity and teams; tabs Timeline, Resolution, Postmortem, Runbook, Agent runs (a patch that needs approval shows "Approve patch" and "Reject" with a reason); agent buttons; details with editable times; linked alerts |
| `/alerts`, `/alerts/:id` | Alert list and detail with acknowledge, resolve, updates, link to incident, agent buttons, escalation (status, pages per level, time of the next level, "Escalate now"), "By an agent · waiting for a person", "Resolved by an agent · waiting for a person" and "Resolved under an approved runbook" badges, and "Resolved by" in Details |
| `/oncall?team=<slug>` | Who is on call now for each schedule; for one team: schedules with a 14-day plan (overrides in yellow, nobody on call in red), overrides (add, remove), members (team owners add, remove and promote; locked when identity provider groups manage the team). Team members can add only themselves as override. Escalation policies of the team: levels with schedules and people, minutes to acknowledge, repeat, team default (team owners create, change and delete). Runbooks for agents of the team: match, allowed tools, status and procedure (everyone with write access drafts; team owners approve, revoke and change approved runbooks).  The runbook card shows a warning when `agents.auto_remediation` is off for the team, with who blocked it and the consequences for automatic runbook runs. |
| `/reports` | Period presets and custom range (whole days in the time zone of the browser: from local midnight of the first day to local midnight after the last day, end excluded), multi-select teams and severities, stat tiles, chart, team table, longest incidents |
| `/settings/*` | Policies (scoped, enforcement, request change), change requests, agents, LLM provider, MCP (server info and tool gateway), teams and projects (administrators link identity provider groups), users, API tokens (administrators can add the SCIM scope), audit (administrators: health of the audit stream and each sink, what is recorded, verify command) |

## Behavior

- Live updates: one `EventService.Subscribe` stream per browser tab. It reconnects when the stream ends. Each `useLive` listener declares the event types or the subject it needs; the tab asks the server only for their union, so most tabs never get escalation pages or timeline entries. When a page opens or closes and the union changes, the tab opens the new stream first and closes the old one after the new one is connected; listeners that joined since the previous stream reload once then, because an event may have arrived before the new stream was connected. Pages reload only the data an event concerns. `ping` events keep the connection open. The client adds two signals: `live.connected` (first ping of each reconnected stream) and `live.disconnected`. The first connect of a tab is no resync, because the pages loaded their data just before. Events sent while the stream was down are lost, so `live.connected` after a reconnect and the server's `events.resync` reach every listener, whatever its filter: every open page (lists, counts, incident, alert, on-call, settings) reloads. The server sends `events.resync` when a slow tab let its event buffer fill. A stream that ends with `unauthenticated` shows the sign-in page and does not reconnect.
- People: the interface never loads all users. A name (commander, on call, "for" a person) asks the server for the ids of the screen in one `ListUsers` call with `ids` and keeps the answer. Until the answer is there, the name shows "…"; an id the server does not know shows "Unknown". Person pickers search the server by name or email after 2 characters and show the first 50 matches. The incident commander and team member pickers are one text field: the matches show as suggestions directly below it while the user types, and a click, or the arrow keys and Enter, picks one. Escape or leaving the field closes the suggestions. The escalation target picker searches in "Find a person" and shows the matches in the list of each level. Settings → Users lists all users for administrators. For other people it shows "Start typing a name or email." until they type 2 characters.
- The Alerts badge in the sidebar is the exact number of firing alerts, not the length of a page. It takes the number from `firing` in each `alert.created` and `alert.updated` event, so no tab asks the server for it per alert. It calls `CountAlerts` at sign-in and on `live.connected`. When the server does not answer or the live stream is down, the badge shows no number: an unknown count is never shown as a stale one.
- Load: one event reaches every open tab at the same moment. A page that reloads for an event any tab can get (lists, on-call, settings) waits a random time up to 5 seconds first, and events that arrive in that time join the same reload. The Alerts and Incidents lists patch themselves: `alert.created`, `alert.updated`, `incident.created` and `incident.updated` carry the changed row (`item`), and the list inserts, replaces or removes it by its own filter and order (`web/src/lib/patch.ts`). A new row after the last one of a page that has more pages is left for that page. A list reloads, after the random spread, only when events were lost (`live.connected` after a reconnect, `events.resync`), for an event without `item`, with a text search (the client cannot check it) or with more pages loaded. Escalation events (`alert.paged`, ...) and `incident.timeline` change no column and do nothing. A hidden tab makes no reloads: it remembers that an event arrived and reloads once when it becomes visible. Reconnect attempt n waits 1 second plus a random time up to 10 × 2ⁿ seconds (at most 60 seconds); after a stream that lived 60 seconds, n starts again at 0. So open tabs do not send their reloads in the same second after an alert storm or a server restart. `load/LoadGen.java` copies these rules; change both together.
- Sign-in state: only `unauthenticated` shows the sign-in page. Other errors when the app loads the signed-in user (server restart, overload, database outage) keep the spinner and try again with the reconnect delays.
- A detail page (incident, alert) that has its data keeps it when a reload fails, and shows the error in a toast. "Incident not found" and "Alert not found" show only when the first load fails.
- A list that fails to load shows "Mayday could not load the …" with the reason and "Try again". It never shows the empty state ("No alerts") in place of an error.
- Voice: a microphone button on each long text field uses the Web Speech API. Stylus input (for example Apple Pencil Scribble) works in all text fields.
- Keyboard: `g i`, `g a`, `g o`, `g r`, `g s` go to incidents, alerts, on-call, reports, settings. `Ctrl/⌘ + Enter` posts a timeline update.
- Viewers see no write controls.
- Reports and settings are separate chunks that load on first use. Hashed assets are cached for one year.

## Positive use cases

- During an incident, the commander keeps the incident page open. Agent findings and teammates' notes appear without reload.
- A team admin opens Settings → Policies, sees a lock on a setting and sends a change request.
- An administrator opens Settings → Audit and sees that the Sentinel sink retries after an error and has lost no record.
- A member is sick. A colleague opens On-call, selects the team and adds themselves as override until Friday. The "now" card shows the colleague and an Override badge on all open browsers.

- A team owner opens On-call, creates the policy "Default" with Primary (5 minutes), Secondary (10 minutes) and themselves, and marks it as the team default.
- A responder opens a firing alert, sees that level 1 was paged 4 minutes ago and presses "Escalate now".

- A commander opens an incident, types "qu" in Commander and picks Quinn from the suggestions. The field shows "Quinn Commander · quinn@example.com".
- An org has 40,000 people. A team owner types "ana" in "Add member" on the Members card and adds Ana from the suggestions. Ana's email sorts far after the first page of users.

## Negative use cases

- The network drops for a minute while the commander has an incident open, and a teammate resolves it. When the stream reconnects, the incident page reloads and shows "Resolved".
- The server stops while a tab is open. The Alerts page shows "Mayday could not load the alerts" and the badge shows no number. When the server is back, the stream reconnects and both reload.
- The database is down when a person opens Mayday. The app shows the spinner, not the sign-in page, and loads when the database is back.
- An alert storm sends 200 alerts in 10 seconds to 1,000 open Alerts pages. Each page patches its list 200 times in memory; the server loads no list for them.
- An administrator disables a user who has Mayday open. Within one ping (25 seconds) the stream ends and the tab shows the sign-in page.

- A session expires: the next call returns `UNAUTHENTICATED` and the login page appears.
- The browser has no speech recognition: the microphone button is hidden.
- A commander types one character in Commander: no suggestions show and no search goes to the server.
- A member opens `/settings/audit`: the Audit tab is not shown and the status call returns `PERMISSION_DENIED`.

## Rebuild checklist

`npm run build` (it runs `npm run gen` first) must pass type checking. The browser protocol through the gateway is in `GatewayContractTest`. The main flows in the browser are in `UseCaseTest` (`make e2e`). Do not edit `src/gen`; change `proto/` and generate again.
