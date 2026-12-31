# Slack

Mayday sends each escalation page as a direct message in Slack. A person acknowledges or resolves the alert with a button, and declares an incident with a command.

| In Slack | In Mayday |
|---|---|
| Button **Acknowledge** or **Resolve** on a page | The alert changes. The message shows who did it. |
| `/mayday declare SEV2 checkout Card payments fail` | A new incident for the team with the alert label `checkout` |
| `/mayday ack <alert id or link>` | The alert is acknowledged |
| `/mayday resolve <alert id or link> <what fixed it>` | The alert is resolved, with the note |
| `/mayday` | The list of the commands |

Only the person who types a command sees the answer.

## Set up

1. Open https://api.slack.com/apps, select **Create New App** → **From a manifest**, and select the workspace.
2. Paste this manifest. Replace `mayday.example.com` with the host of your Mayday.

   ```yaml
   display_information:
     name: Mayday
   features:
     bot_user:
       display_name: Mayday
       always_online: true
     slash_commands:
       - command: /mayday
         url: https://mayday.example.com/slack/commands
         description: Declare an incident, acknowledge or resolve an alert
         usage_hint: declare SEV2 checkout Card payments fail
   oauth_config:
     scopes:
       bot: [commands, chat:write, im:write, users:read, "users:read.email"]
   settings:
     interactivity:
       is_enabled: true
       request_url: https://mayday.example.com/slack/interactions
   ```

3. Install the app in the workspace.
4. Give Mayday the two secrets of the app and start it again:

   | Secret of the Slack app | Variable | Helm | Terraform |
   |---|---|---|---|
   | **OAuth & Permissions** → Bot User OAuth Token | `MAYDAY_SLACK_BOT_TOKEN` | `slack.botToken` | `slack_bot_token` |
   | **Basic Information** → Signing Secret | `MAYDAY_SLACK_SIGNING_SECRET` | `slack.signingSecret` | `slack_signing_secret` |

5. Type `/mayday` in Slack. The list of the commands comes back.

Slack must reach `https://<public host>/slack/commands` and `/slack/interactions`. If Slack cannot reach your Mayday, set only the bot token: Mayday then sends pages with no buttons.

## Who can do what

- A Slack member is the Mayday account with the same email. The person signs in to Mayday one time first.
- The person has their own Mayday rights to read and write. Administration is not possible from Slack.
- Mayday accepts members of the workspace of the app with a confirmed email. People of other organizations in shared channels cannot act.
- Mayday checks the Slack signature of each request and refuses a request that is more than 5 minutes old. The gateway opens only the two addresses above, and only for `POST`.
- The audit stream records each command and button with the channel `slack` and the person.

## When something fails

- One person has no Slack account: the others get the page, and Mayday marks the page as failed.
- Slack limits the rate: Mayday waits as long as Slack asks, up to 10 seconds, and tries three times.
- With `MAYDAY_PAGING_WEBHOOK_URL` set too, both channels get each page. When one channel fails, the other one still delivers, and the page is marked as failed.
- Mayday refuses a button press: the reason is in the thread of the message.

## Tests

The tests run against WireMock in a container, which answers as the Slack documentation describes. They prove what Mayday sends and accepts. Before the first use, do step 5 and send one page in a real workspace.
