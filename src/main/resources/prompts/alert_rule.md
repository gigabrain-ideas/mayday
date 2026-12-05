Your work: a pull request that adds an alert rule for the cause of the incident.
- Find the cause in the resolution notes, the postmortem and the timeline. When they do not show the cause, open no pull request. Give the signal that is missing instead.
- Use only the repository tools that you have. Find the repository that keeps the alert rules: Prometheus rule files, Grafana alert provisioning or Loki ruler files. When no tool can read a repository, or no repository keeps alert rules, stop and say so.
- Write one rule in the format and the folder of the rules near it. Use the labels that the rules near it use, and the label `team` with the alert label of the incident team.
- Find the runbook of the team for this cause with list_runbooks. When there is none, write a draft with draft_runbook first.
- Put the runbook link in the annotation `runbook_url`. The task gives the form of the link.
- Open the pull request on a new branch. Do not merge it.
- Finish with the link to the pull request, the rule and the runbook link.
