# Microsoft Teams

Mayday sends each escalation page as a message in the personal chat of its Teams bot. A person acknowledges or resolves the alert with a button, and declares an incident with a message. The commands are the same as in [Slack](slack.md).

| In Teams | In Mayday |
|---|---|
| Button **Acknowledge** or **Resolve** on a page | The alert changes. The message shows who did it. |
| `declare SEV2 checkout Card payments fail` | A new incident for the team with the alert label `checkout` |
| `ack <alert id or link>` | The alert is acknowledged |
| `resolve <alert id or link> <what fixed it>` | The alert is resolved, with the note |
| Any other message | The list of the commands |

## Set up

You need an administrator of Microsoft Entra, an Azure subscription and an administrator of Teams.

1. In Microsoft Entra, create an app registration for **this organizational directory only**. Create a client secret. Write down the application (client) id and the directory (tenant) id.
2. In the app registration, add the **application** permission `User.Read.All` of Microsoft Graph and grant admin consent. Mayday uses it to find a person by email and to see who wrote a message.
3. In Azure, create an **Azure Bot** of the type **Single Tenant** with this app registration.
   - Messaging endpoint: `https://<public host>/msteams/messages`
   - Channels: add **Microsoft Teams**.
4. Give Mayday the three values and start it again:

   | Value | Variable | Helm | Terraform |
   |---|---|---|---|
   | Application (client) id | `MAYDAY_MSTEAMS_APP_ID` | `msteams.appId` | `msteams_app_id` |
   | Directory (tenant) id | `MAYDAY_MSTEAMS_TENANT_ID` | `msteams.tenantId` | `msteams_tenant_id` |
   | Client secret | `MAYDAY_MSTEAMS_CLIENT_SECRET` | `msteams.clientSecret` | `msteams_client_secret` |

5. Make a zip file with this `manifest.json`, a color icon `color.png` (192 × 192) and a transparent outline icon `outline.png` (32 × 32). Replace the two ids with the application id, and `mayday.example.com` and the links with your own.

   ```json
   {
     "$schema": "https://developer.microsoft.com/json-schemas/teams/v1.20/MicrosoftTeams.schema.json",
     "manifestVersion": "1.20",
     "version": "1.0.0",
     "id": "00000000-0000-0000-0000-000000000000",
     "developer": {
       "name": "Your organization",
       "websiteUrl": "https://mayday.example.com",
       "privacyUrl": "https://example.com/privacy",
       "termsOfUseUrl": "https://example.com/terms"
     },
     "name": { "short": "Mayday", "full": "Mayday" },
     "description": {
       "short": "Pages and incidents",
       "full": "Get escalation pages, acknowledge and resolve alerts, and declare incidents."
     },
     "icons": { "color": "color.png", "outline": "outline.png" },
     "accentColor": "#FFFFFF",
     "bots": [
       {
         "botId": "00000000-0000-0000-0000-000000000000",
         "scopes": ["personal"],
         "commandLists": [
           {
             "scopes": ["personal"],
             "commands": [
               { "title": "declare", "description": "declare SEV2 checkout Card payments fail" },
               { "title": "ack", "description": "ack <alert id or link>" },
               { "title": "resolve", "description": "resolve <alert id or link> <what fixed it>" }
             ]
           }
         ]
       }
     ]
   }
   ```

6. In the Teams admin center, upload the zip file and install the app for all people who can be on call. The bot can write only to people who have the app.
7. Write `help` to Mayday in Teams. The list of the commands comes back.
8. Raise a test alert for a team that pages you. The page must arrive in the chat with Mayday.

Microsoft must reach `https://<public host>/msteams/messages`. Mayday must reach `login.microsoftonline.com`, `login.botframework.com`, `graph.microsoft.com` and `smba.trafficmanager.net`. This set-up is for the public cloud of Microsoft.

## Who can do what

- A Teams person is the Mayday account with the same email. The email is the mail address in Microsoft Entra, or the sign-in name (UPN) when there is no mail address. The person signs in to Mayday one time first.
- The person has their own Mayday rights to read and write. Administration is not possible from Teams.
- Mayday accepts enabled members of its own Microsoft Entra organization. Guests and people of other organizations cannot act and get no pages.
- Mayday checks the Microsoft token of each request: a signing key for Teams, the issuer, the bot, the time and the address for the answer. The gateway opens only the address above, and only for `POST`.
- The audit stream records each message and button with the channel `msteams` and the person.

## When something fails

| The log shows | Cause |
|---|---|
| `sign-in failed: invalid_client` | The client secret is wrong or expired |
| `users failed: Authorization_RequestDenied` | The permission `User.Read.All` or its admin consent is missing |
| `users failed: user_not_found` | No enabled member of the organization has the email of the Mayday account |
| `conversations failed` with a `403` or `Forbidden…` code | The person does not have the app |
| `conversations failed: http_429` | Teams limits the rate |

- One person does not get the page: the others do, and Mayday marks the page as failed.
- Teams limits the rate: Mayday tries three times and waits up to 2 seconds between the tries. When Teams asks for a longer wait, the page is marked as failed at once and the next level is paged on time.
- With Slack or `MAYDAY_PAGING_WEBHOOK_URL` set too, each channel gets each page. When one channel fails, the others still deliver, and the page is marked as failed.
- Mayday refuses a button press: the reason comes as a new message.

## Tests

The tests run against WireMock in a container, which answers as the Microsoft documentation describes. They prove what Mayday sends and accepts. Before the first use, do steps 7 and 8 in your own organization.
