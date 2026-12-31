variable "kubeconfig" {
  type    = string
  default = "~/.kube/config"
}
variable "kube_context" {
  type    = string
  default = null
}
variable "namespace" {
  type    = string
  default = "mayday"
}
variable "image_repository" {
  type    = string
  default = "ghcr.io/your-org/mayday"
}
variable "image_tag" {
  type    = string
  default = "0.1.0"
}
variable "public_url" { type = string }
variable "admin_emails" {
  type    = list(string)
  default = []
}
variable "database_url" {
  description = "postgresql://host:5432/db"
  type        = string
}
variable "database_user" {
  type    = string
  default = ""
}
variable "database_password" {
  type      = string
  default   = ""
  sensitive = true
}
variable "oidc_issuer" {
  type        = string
  default     = ""
  description = "OpenID Connect issuer (Keycloak realm). Mayday accepts only its access tokens."
}
variable "oidc_audience" {
  type        = string
  default     = "mayday"
  description = "Audience that access tokens must name."
}
variable "oidc_web_client_id" {
  type        = string
  default     = "mayday-web"
  description = "Public client of the web interface (authorization code flow with PKCE)."
}
variable "oidc_client_id" {
  type        = string
  default     = "mayday"
  description = "Confidential client that exchanges tokens for agent runs. Its secret is oidc_client_secret."
}
variable "oidc_groups_claim" {
  type        = string
  default     = "groups"
  description = "Claim with the groups of the person. Empty turns group sync from sign-in off."
}
variable "groups_auto_create" {
  type        = bool
  default     = false
  description = "Identity provider groups that no team links to create teams."
}
variable "groups_filter" {
  type        = string
  default     = ""
  description = "Regular expression. Only matching groups create teams."
}
variable "groups_owner_suffix" {
  type        = string
  default     = ""
  description = "Group <name><suffix> is the owner group of the team of group <name>."
}
variable "oidc_client_secret" {
  type      = string
  default   = ""
  sensitive = true
}
variable "anthropic_api_key" {
  type      = string
  default   = ""
  sensitive = true
}
variable "frontend_image_repository" {
  description = "Image of the front-end (web interface). It has the same tag as the Mayday image."
  type        = string
  default     = "ghcr.io/your-org/mayday-frontend"
}
variable "route_host" {
  description = "Host of the web interface, the HTTP API and gRPC on the Gateway of the cluster. Empty = no HTTPRoute."
  type        = string
  default     = ""
}
variable "gateway_name" {
  description = "Gateway (Gateway API) that ends the TLS of the clients and presents a client certificate to Envoy."
  type        = string
  default     = "shared-gateway"
}
variable "gateway_namespace" {
  type    = string
  default = "gateway-system"
}
variable "gateway_section" {
  description = "HTTPS listener of the Gateway."
  type        = string
  default     = "https"
}
variable "envoy_tls_secret" {
  description = "Secret with tls.crt, tls.key and ca.crt of the Envoy sidecar (for example from cert-manager). Empty: mayday-envoy-tls."
  type        = string
  default     = ""
}
variable "envoy_ca_config_map" {
  description = "ConfigMap with ca.crt, the CA of the Envoy certificate, for the Gateway (for example from trust-manager). Empty: mayday-envoy-ca."
  type        = string
  default     = ""
}

# ---- Internal agent (LLM provider). An empty value leaves the setting to the web interface. ----
variable "llm_provider" {
  description = "anthropic or openai (OpenAI-compatible API)."
  type        = string
  default     = ""
}
variable "llm_base_url" {
  description = "Base URL of the provider or AI gateway, for example https://ai-gateway.example.com/v1."
  type        = string
  default     = ""
}
variable "llm_model" {
  type    = string
  default = ""
}
variable "llm_auth_style" {
  description = "api_key (x-api-key) or bearer (Authorization: Bearer). Empty follows the provider."
  type        = string
  default     = ""
}
variable "llm_credential" {
  description = "none, static, oauth2 or file. Empty with workload_identity_audience set: oauth2."
  type        = string
  default     = ""
}
variable "llm_api_key" {
  description = "API key for llm_credential = static."
  type        = string
  default     = ""
  sensitive   = true
}
variable "llm_issuer" {
  description = "OIDC issuer. Mayday reads the token endpoint from its metadata."
  type        = string
  default     = ""
}
variable "llm_token_url" {
  description = "OAuth 2.0 token endpoint, when the issuer publishes no metadata."
  type        = string
  default     = ""
}
variable "llm_grant" {
  description = "client_credentials (default) or token_exchange (RFC 8693)."
  type        = string
  default     = ""
}
variable "llm_client_auth" {
  description = "basic (default, client_secret_basic) or post (client_secret_post)."
  type        = string
  default     = ""
}
variable "llm_client_id" {
  type    = string
  default = ""
}
variable "llm_client_secret" {
  description = "OAuth 2.0 client secret. Leave empty for workload identity."
  type        = string
  default     = ""
  sensitive   = true
}
variable "llm_scope" {
  description = "OAuth 2.0 scope, for example ai-gateway.invoke."
  type        = string
  default     = ""
}
variable "llm_token_params" {
  description = "Extra OAuth 2.0 token request fields, for example { audience = \"https://ai-gateway.example.com\" }."
  type        = map(string)
  default     = {}
}
variable "llm_headers" {
  description = "Custom headers for each gateway call, for example { \"x-company-agent-id\" = \"mayday-prod\" }."
  type        = map(string)
  default     = {}
}
variable "workload_identity_audience" {
  description = "Audience of the projected service account token for workload identity federation. Empty turns it off."
  type        = string
  default     = ""
}
variable "service_account_annotations" {
  description = "Annotations of the service account that Mayday creates, for example for your cloud's workload identity. Empty: no service account is created."
  type        = map(string)
  default     = {}
}
variable "pod_labels" {
  description = "Extra pod labels."
  type        = map(string)
  default     = {}
}
variable "token_proxy_upstream" {
  description = "AI gateway URL for the token-proxy sidecar. Empty turns the sidecar off."
  type        = string
  default     = ""
}

# ---- Tracing ----
variable "otel_endpoint" {
  description = "OTLP/HTTP endpoint, for example http://otel-collector.observability:4318. Empty turns tracing off."
  type        = string
  default     = ""
}
variable "otel_sampling" {
  description = "Ratio of traces to keep, 0.0 to 1.0. Empty uses the Mayday default."
  type        = string
  default     = ""
}
variable "otel_capture_content" {
  description = "Export prompts, responses and tool arguments. They can contain incident data."
  type        = bool
  default     = false
}
variable "otel_browser" {
  description = "Relay spans of the web interface to the OTLP endpoint."
  type        = bool
  default     = false
}
variable "latency_histograms" {
  description = "Histogram buckets for http_server_requests and grpc_server, for p95 and p99 in PromQL."
  type        = bool
  default     = false
}
variable "trace_url_template" {
  description = "Link from a run to its trace. {traceId} is the placeholder."
  type        = string
  default     = ""
}

# ---- Audit stream (docs/deployment.md (Audit stream)) ----
variable "audit_sinks" {
  description = "Audit sinks: stdout, file, http, loki, sentinel or none."
  type        = list(string)
  default     = ["stdout"]
}
variable "audit_reads" {
  description = "Record allowed reads. Refusals are always recorded."
  type        = bool
  default     = true
}
variable "audit_key" {
  description = "HMAC key of the audit hash chain. Give it to auditors. Empty: derived from the secret key."
  type        = string
  default     = ""
  sensitive   = true
}
variable "audit_http_url" {
  description = "Sink http: URL of the collector (Splunk HEC, Elastic, Vector)."
  type        = string
  default     = ""
}
variable "audit_http_format" {
  description = "Sink http: json (array) or ndjson."
  type        = string
  default     = "json"
}
variable "audit_http_headers" {
  description = "Sink http: headers as name=value,name2=value2, for example Authorization=Splunk <token>."
  type        = string
  default     = ""
  sensitive   = true
}
variable "audit_loki_url" {
  description = "Sink loki: Loki base URL, for example http://loki-gateway.monitoring."
  type        = string
  default     = ""
}
variable "audit_loki_tenant" {
  description = "Sink loki: tenant (X-Scope-OrgID)."
  type        = string
  default     = ""
}
variable "audit_loki_user" {
  description = "Sink loki: basic auth user."
  type        = string
  default     = ""
}
variable "audit_loki_password" {
  description = "Sink loki: basic auth password."
  type        = string
  default     = ""
  sensitive   = true
}
variable "audit_loki_labels" {
  description = "Sink loki: extra labels as name=value,name2=value2."
  type        = string
  default     = ""
}
variable "audit_sentinel_endpoint" {
  description = "Sink sentinel: data collection endpoint URL."
  type        = string
  default     = ""
}
variable "audit_sentinel_dcr_id" {
  description = "Sink sentinel: immutable id of the data collection rule."
  type        = string
  default     = ""
}
variable "audit_sentinel_stream" {
  description = "Sink sentinel: stream of the data collection rule."
  type        = string
  default     = "Custom-MaydayAudit_CL"
}
variable "audit_sentinel_tenant_id" {
  description = "Sink sentinel: Microsoft Entra tenant id."
  type        = string
  default     = ""
}
variable "audit_sentinel_client_id" {
  description = "Sink sentinel: application (client) id with Monitoring Metrics Publisher on the rule."
  type        = string
  default     = ""
}
variable "audit_sentinel_client_secret" {
  description = "Sink sentinel: client secret. Empty with Azure workload identity."
  type        = string
  default     = ""
  sensitive   = true
}

# ---- Slack (docs/slack.md) ----
variable "slack_bot_token" {
  description = "Bot token of the Slack app (xoxb-...). Mayday sends pages as direct messages. Empty: Slack is off."
  type        = string
  default     = ""
  sensitive   = true
}
variable "slack_signing_secret" {
  description = "Signing secret of the Slack app, for the /mayday command and the buttons of a page. Empty: pages only."
  type        = string
  default     = ""
  sensitive   = true
}

# ---- Microsoft Teams (docs/msteams.md) ----
variable "msteams_app_id" {
  description = "Application (client) id of the Teams bot. Mayday sends pages to the personal chat and takes commands. Empty: Teams is off."
  type        = string
  default     = ""
}
variable "msteams_tenant_id" {
  description = "Directory (tenant) id of the Microsoft Entra organization of the bot. Required with msteams_app_id."
  type        = string
  default     = ""
}
variable "msteams_client_secret" {
  description = "Client secret of the app registration of the bot. Required with msteams_app_id."
  type        = string
  default     = ""
  sensitive   = true
}

# ---- Escalation pages (docs/api.md (Page webhook)) ----
variable "paging_webhook_url" {
  description = "Endpoint that receives each escalation page as JSON (chat bridge, SMS gateway, push service). Empty: pages are only shown in Mayday."
  type        = string
  default     = ""
}
variable "paging_webhook_secret" {
  description = "Signs each page: X-Mayday-Signature = sha256=HMAC(secret, timestamp + \".\" + body)."
  type        = string
  default     = ""
  sensitive   = true
}
variable "paging_webhook_headers" {
  description = "Extra headers as name=value,name2=value2, for example Authorization=Bearer <token>."
  type        = string
  default     = ""
  sensitive   = true
}
