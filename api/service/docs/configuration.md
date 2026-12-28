# Overview

Support Bot service is a Spring Boot application, which means that it has certain
[conventions](https://docs.spring.io/spring-boot/reference/features/external-config.html#features.external-config.files)
regarding its configuration.

# General approach
Support Bot docker image will contain a jar file under `/application` folder.
Since it's a Spring Boot application, you can mount your `application.yaml` with configurations to `/application/application.yaml`
and the app should automatically find your configuration.

Support Bot already has the default configuration provided.
You might want to adjust it for your own needs.
In the next section, you'll find default values and configuration options specific to Support Bot.

> Note: Spring Boot provides a lot of configuration options. Address Spring documentation for more information.

# Default Configuration

The block below mirrors the shipped `application.yaml`. Spring's own `spring.security.oauth2.client`
registrations are omitted: they are driven entirely by the SSO environment variables documented
under [Single Sign-On](#single-sign-on-sso).

```yaml
server:
  port: 8080
  shutdown: graceful
  max-http-request-header-size: 65536 # 64KB

management:
  server:
    port: 8081
  endpoints:
    web:
      base-path: /
      exposure:
        include: health, prometheus
  metrics:
    distribution:
      percentiles-histogram:
        http:
          server:
            requests: true

security:
  jwt:
    secret: ${JWT_SECRET} # Required; at least 256 bits
    expiration: 24h
  oauth2:
    # Proxied OAuth: the API validates redirect_uri origin against this URL — set UI_ORIGIN to match NEXTAUTH_URL on the UI.
    redirect-uri: ${UI_ORIGIN:http://localhost:3000}/login
    # Omit login-providers to register every IdP with full credentials; a non-empty list restricts to those ids, e.g. [dex].
    # login-providers:
    #   - dex
  cors:
    allowed-origins: ${CORS_ALLOWED_ORIGINS:} # Comma-separated domains allowed to call the API from a browser (https root + subdomains); "*" = any; empty = no CORS headers
  test-bypass:
    enabled: false # Never enable outside automated tests
  allow-list: # Who may log in. Leave both empty to allow every authenticated identity.
    emails: ${ALLOWED_EMAILS:}
    domains: ${ALLOWED_DOMAINS:}

spring:
  lifecycle:
    timeout-per-shutdown-phase: 30s
  main:
    banner-mode: off
  application:
    name: support-bot
  cloud:
# Uncomment in case you require Azure integration
#     azure:
#       profile:
#         tenant-id: ${AZURE_TENANT_ID}
#       credential:
#         client-id: ${AZURE_CLIENT_ID}
#         client-secret: ${AZURE_CLIENT_SECRET}
    gcp:
      core:
        enabled: false # enable only in case GCP integration is enabled
      credentials:
        scopes: [ "https://www.googleapis.com/auth/cloud-identity.groups.readonly" ]
  datasource:
    url: ${DB_URL:jdbc:postgresql://localhost:5432/postgres}
    username: ${DB_USERNAME:postgres}
    password: ${DB_PASSWORD:postgres}
    hikari:
      connection-init-sql: SET search_path TO "${app.db.schema}"
      data-source-properties:
        reWriteBatchedInserts: true
  flyway:
    default-schema: ${app.db.schema}
    schemas: ${app.db.schema}

app:
  db:
    schema: ${DB_SCHEMA:public} # Postgres schema for all tables and migrations; use a dedicated one on a shared database

elevate:
  base-url: ${ELEVATE_BASE_URL:}
  client-id: ${ELEVATE_CLIENT_ID:}
  client-secret: ${ELEVATE_CLIENT_SECRET:${ELEVATE_API_KEY:}}
  connect-timeout: ${ELEVATE_CONNECT_TIMEOUT:5s}
  read-timeout: ${ELEVATE_READ_TIMEOUT:30s}
  max-insights-page-response-bytes: ${ELEVATE_MAX_INSIGHTS_PAGE_RESPONSE_BYTES:16777216}
  max-insights-snapshot-response-bytes: ${ELEVATE_MAX_INSIGHTS_SNAPSHOT_RESPONSE_BYTES:67108864}
  max-server-retry-delay: ${ELEVATE_MAX_SERVER_RETRY_DELAY:1m}
  status-interval: ${ELEVATE_STATUS_INTERVAL:1h}
  sync-interval: ${ELEVATE_SYNC_INTERVAL:12h}
  sync-timeout: ${ELEVATE_SYNC_TIMEOUT:10m}
  max-pages-per-resource: ${ELEVATE_MAX_PAGES_PER_RESOURCE:100}
  max-total-entities: ${ELEVATE_MAX_TOTAL_ENTITIES:20000}
  max-materialized-relationships: ${ELEVATE_MAX_MATERIALIZED_RELATIONSHIPS:100000}
  sync-retry-burst-attempts: ${ELEVATE_SYNC_RETRY_BURST_ATTEMPTS:3}
  sync-retry-initial-delay: ${ELEVATE_SYNC_RETRY_INITIAL_DELAY:30s}
  sync-retry-max-delay: ${ELEVATE_SYNC_RETRY_MAX_DELAY:5m}
  agent-name: ${ELEVATE_AGENT_NAME:Support Bot}
  support-bot-url: ${SUPPORT_BOT_URL:${UI_ORIGIN:http://localhost:3000}}
  version: ${SUPPORT_BOT_VERSION:dev}

slack:
  mode: socket # socket (default, no public ingress needed) or http
  enable-request-verification: true # Verify Slack signatures on incoming requests (http mode)
  client:
    methods-base-url: "" # Override the Slack API base URL; only for tests against a mock
  creds: # Credentials of Slack App
    token: ${SLACK_TOKEN} # Token like: xoxb-abc-def
    socket-token: ${SLACK_SOCKET_TOKEN} # Token like: xapp-1-abc-def-ghi
    signing-secret: ${SLACK_SIGNING_SECRET} # Token like: 1234567890abcdef
  ticket:
    # Recommended: monitor one or more channels via `channels`, each with its own `track` mode:
    #   QUERIES - only normal support queries (PR detection disabled)
    #   PRS     - only PR-link tickets (the normal query/reaction flow is suppressed)
    #   BOTH    - both (default when `track` is omitted)
    # When `channels` is non-empty it takes precedence over the deprecated `channel-id` below.
    # channels:
    #   - name: product-support
    #     id: C1234567890
    #     track: BOTH
    #   - name: product-support-pr
    #     id: C2345678901
    #     track: PRS
    #   - name: product-support-queries
    #     id: C3456789012
    #     track: QUERIES
    # Deprecated: legacy single-channel config, kept for backward compatibility. Equivalent to one
    # `channels` entry tracking BOTH; prefer `channels` above for new deployments.
    channel-id: ${SLACK_TICKET_CHANNEL_ID:} # Channel ID (C1234567890) where tenants post queries
    expected-initial-reaction: eyes # Reaction to trigger ticket creation -- emoji name needs to already exist in slack
    response-initial-reaction: ticket # Reaction posted when ticket is created -- emoji name needs to already exist in slack
    resolved-reaction: white_check_mark # Reaction posted when ticket is resolved -- emoji name needs to already exist in slack
    escalated-reaction: rocket # Reaction posted when ticket is escalated -- emoji name needs to already exist in slack

ticket:
  staleness-check-job: # Job that check for stale tickets – open tickets that didn't have any interactions over some period
    enabled: true
    find-stale-cron: 0 0 9 * * 1-5 # Schedule for identifying stale tickets
    time-to-stale: 3d
    remind-about-stale-cron: 0 10 9 * * 1-5 # Schedule for reminding about stale tickets in case no action is performed
    stale-reminder-interval: 1d
  assignment: # Auto-assign (store to the DB) tickets to the first user who reacts with the configured emoji
    enabled: true
    encryption: # Encrypt assignee Slack user IDs before storing
      enabled: true
      key: ${TICKET_ASSIGNMENT_ENCRYPTION_KEY:} # Encryption key (AES-256-GCM). Required when encryption.enabled=true; assignment skipped if missing.

escalation-acknowledgement: # Record when the escalated team first responds to a manual escalation, and show it on the Escalation dashboard (see ADR-014)
  enabled: ${ESCALATION_ACKNOWLEDGEMENT_ENABLED:false} # Only escalations opened while this is on are tracked

enums:
  # Codes are immutable primary keys: unique and non-blank within each list (and across the static
  # platform teams). The app validates this at startup and fails fast on a duplicate/blank code.
  escalation-teams: # Teams available for query escalation
    - label: wow # Label showed on the UI
      code: wow # Team ID. Must be unique. Have to match a platform team code unless platform-integration.fetch.ignore-unknown-teams is set to true
      group-ref: "slack:S08948NBMED" # Slack usergroup tagged on escalations. For a non-Slack ref (google:/azure:/static:) also set slack-mention-group-id.
      # Members of the tagged Slack usergroup, and of the platform team with the same code, can use Link Issues on tickets escalated to this team, and acknowledge its escalations while escalation-acknowledgement.enabled is true (see ADR-014).
      # slack-mention-group-id: S08948NBMED # Slack usergroup to mention when group-ref is not a slack: ref
      # slack-group-id: S08948NBMED # Deprecated alias for group-ref: "slack:<id>"; logs a warning, removed in a future release
  tags: # Ticket tags
    - label: Ingresses # Label showed on the UI
      code: ingresses # Tag ID
    - label: Networking
      code: networking
    # - label: Product A
    #   code: product-a
    #   product: true # Marks a tag as a product; the Support Summary page breaks tickets down by product tags
    - label: Persistence/Brokers
      code: persistence-brokers
    - label: Observability
      code: observability
    - label: DNS
      code: dns
  impacts: # Ticket impacts
    - label: Production Blocking # Label showed on the UI
      code: productionBlocking # Impact ID
    - label: BAU Blocking
      code: bauBlocking
    - label: Abnormal Behaviour
      code: abnormalBehaviour

platform-integration: # Whether to enable platform integration to automatically scrape for teams and members
  enabled: true
  fetch:
    max-concurrency: 64 # Maximum number of concurrent requests when fetching team data
    timeout: 30s # Timeout for fetching all team data
    ignore-unknown-teams: false # Whether to allow escalation teams that don't exist in platform teams.
                                 # If false, startup will fail if any escalation team is not found in platform teams.
                                 # If true, escalation-only teams are allowed (they will have only 'escalation' type).
  kubernetes: # Client settings for the core-platform / k8s-generic scrapers
    disable-http-proxy: false
    base-url: "" # Empty = in-cluster / kubeconfig discovery
  static-user: # Explicit email -> group map; the simplest identity source. Groups are referenced as group-ref: static:<group>
    enabled: true
    users:
      wow-group:
        - wow1@test.com
  jwt-groups: # Optional: map Dex ID-token group claims (LDAP) into platform tenant teams
    enabled: false # When true, merges mapped teams for OAuth provider "dex" only; Google/Azure still use static-user / Azure / GCP below
    claim-name: groups # OIDC claim to read (Dex LDAP connector should populate this)
    mappings: # One mapping per LDAP group value Dex puts in `groups`; a value matches at most one mapping
      - group-ref: "jwt:developers" # LDAP group cn when Dex groupSearch nameAttr is cn (or full DN if Dex emits that)
        team-code: wow # Platform/escalation team code from teams-scraping / enums (adds TENANT + ESCALATION → ESCALATION app role)
      - group-ref: "jwt:support-admins"
        team-code: support # Must match team.support.code (→ SUPPORT_ENGINEER role)
      - group-ref: "jwt:ldap-leadership"
        team-code: support-leadership # Must match team.leadership.code (→ LEADERSHIP role)
      # claim-values: [<group>] is the deprecated form of group-ref: "jwt:<group>"; only its first entry is honoured
  gcp:
    app-name: Support Bot # Used by GCP client
    enabled: false
    client:
      base-url: "" # Override only for testing against a mock
  azure:
    enabled: false
    client:
      base-url: "" # Override only for testing against a mock
      log-level: ${AZURE_CLIENT_LOG_LEVEL:NONE} # Graph client HTTP logging (OkHttp): NONE | BASIC | HEADERS | BODY
  teams-scraping: # team-name <-> cloud group id scrapper configuration
    static: # Explicitly-listed teams (no cloud scraping); each team's members come from its group-ref
      enabled: true
      teams:
        - name: My Team # display value shown in the UI
          code: my-team # optional immutable identity used for mapping (ticket/escalation refs + escalation<->platform join); defaults to name
          group-ref: static:my-group # group whose members belong to the team: static:<group>, slack:<usergroup id>, google:<group email>, azure:<group id>
          # attributes: # optional extra values about the team, returned on teams in the API; e.g. the attribute team groups are built from
          #   department: Department A
    core-platform: # Scraper specific to CECG's Core Platform
      enabled: false
    k8s-generic: # A generic scraper that might be used in any K8S environment
      enabled: false
      config:
        api-version: v1
        api-group: ""
        kind: Namespace # Search for namespaces with the following filter
        namespace: null # Namespace filter, null for global resources
        filter:
          name-regexp: null # Regexp filter for namespace names
          label-selector: "root.tree.hnc.x-k8s.io/depth" # Label selector filter for namespace labels. Look [here](https://kubernetes.io/docs/concepts/overview/working-with-objects/labels/) for syntax
        teamName: # Will use the namespace name from resource.metadata.name as a team name
          cel-expression: resource.metadata.name
        groupRef: # Will use the `group-id` annotation as a group reference, e.g. Azure group id, GCP Group email. Supposed to be changed to a real configuration.
          cel-expression: resource.metadata.annotations.group-id
        # Optional extra string values per team, read from the same resource. Returned as `attributes` on teams in
        # API responses (/team, /user), omitted when empty. Startup logs how many resources got each attribute.
        # - Attributes never change which teams are found. Like teamName and groupRef, a malformed `attributes` block or
        #   expression fails startup. An expression that fails on a resource, or doesn't return a string, leaves the
        #   attribute unset on that team; the first failure per attribute is logged as a warning, and the startup
        #   summary gives the count. Blank values count as unset.
        # - Use kebab-case or camelCase names. A name containing dots needs brackets, e.g. "[team.region]".
        # - Start the optional `?` steps after a plain path, at most two in a row, as below.
        attributes:
          tier: # Attribute name, e.g. a team's support tier
            cel-expression: resource.metadata.?labels.?tier # `?` makes each step optional: resources without the label silently get no attribute

team:
  support:
    name: Core Support # Label showed on the UI
    code: support # Immutable team code; jwt-groups mappings and escalation refs point at it
    group-ref: "slack:S08948NBMED" # Members get ROLE_SUPPORT_ENGINEER. Deprecated alias: slack-group-id: <id>
    static: # Optional explicit roster instead of group resolution
      enabled: false
      members:
        - email: someone@company.com
          slack-id: U0123456781
  leadership:
    name: Support Leadership # Label showed on the UI
    code: support-leadership # Immutable team code
    group-ref: "slack:S08948NBMED" # Members get ROLE_LEADERSHIP
    static:
      enabled: false
      members: []

homepage: # Bot homepage configuration
  useful-links: # Adds a "Useful Links" section to the Slack Home tab
    - title: Weekly Trends # Link title
      url: https://grafana.example.com/d/support-weekly-trends # Link URL
      description: Ticket volume and response performance over the last week # Optional description
    - title: Ticket Insights
      url: https://grafana.example.com/d/support-ticket-insights
      description: Lifecycle metrics and SLA adherence for active tickets
    - title: Escalation Overview
      url: https://grafana.example.com/d/support-escalations
      description: Escalation rate and resolution timing per team
    - title: Tag Insights
      url: https://grafana.example.com/d/support-tag-insights
      description: Request distribution and trends by tag

ai: # AI powered features
  sentiment-analysis: # Analyze tenant and support sentiment per ticket
    enabled: false

rbac: # Restrict ticket creation/editing for tenants
  enabled: true

mock-data: # Generate mock data in case DB is empty. Purely for testing/demo purposes
  enabled: false

metrics: # Prometheus metrics populated from database
  enabled: false # Off by default; set to true to publish ticket metrics
  refresh-interval: 60s # How often to refresh ticket metrics e.g. 60s

# PR review tracking — detects PR/MR links in support threads and manages their lifecycle
# (SLA tracking, escalation, auto-close). Full operator reference (token permissions, per-repo
# settings, GitLab, message customisation) is in the "PR review tracking" section under Integrations below.
pr-review-tracking:
  enabled: false # Feature flag — off by default
  poll-cron: 0 0 9-18 * * 1-5 # Cron for the lifecycle poller (default: business hours Mon–Fri UTC)
  pr-emoji: pr # Slack reaction added to the ticket's top-level message when a PR/MR is tracked — must already exist in your workspace
  # outcome-emojis: # Optional: swap pr-emoji for an outcome emoji once every PR on the ticket has resolved
  #   merged: <emoji-name> # Merged or approved and ready to merge, and any ticket with several PRs
  #   closed: <emoji-name> # The ticket's only PR closed without merging
  tags: # Required when enabled: tag code(s) from enums.tags applied when the bot auto-closes the ticket
    - <tag-code>
  impact: <impact-code> # Required when enabled: impact code from enums.impacts applied on auto-close
  repositories: # Repositories to watch. At least one entry is required when enabled.
    - name: my-org/my-repo # org/repo (GitHub) or group/.../project (GitLab)
      # provider: github # github (default) | gitlab
      owning-team: <team-code> # Team code from enums.escalation-teams — chased when the SLA is breached
      sla:
        default: 48h # SLA duration (e.g. 48h, 7d). See the reference below for file-based and per-path SLAs.
  sla-discovery:
    cache: PT24H # How long to cache SLA files fetched from repositories
  github: # Required if any repo uses provider: github, or documentation analysis uses its GitHub source
    api-base-url: ${GITHUB_API_BASE_URL:https://api.github.com}
    auth-mode: ${GITHUB_AUTH_MODE:token} # token | app
    token: ${GITHUB_TOKEN:} # Personal Access Token — used only when auth-mode=token
    app-id: ${GITHUB_APP_ID:} # GitHub App ID — used only when auth-mode=app
    installation-id: ${GITHUB_APP_INSTALLATION_ID:} # GitHub App installation ID — used only when auth-mode=app
    private-key-pem: ${GITHUB_APP_PRIVATE_KEY_PEM:} # Private key input — used only when auth-mode=app
                                                     # Accepts raw PEM content or base64-encoded PEM
  gitlab: # Required only if any repo uses provider: gitlab
    api-base-url: ${GITLAB_API_BASE_URL:https://gitlab.com/api/v4} # must include /api/v4, no trailing slash
    token: ${GITLAB_TOKEN:}

# LLM configuration, shared by the knowledge-gap analysis run and the Support Summary page (/summary).
# `provider` is the one switch for both features. Full operator reference is in the
# "Analysis (knowledge-gap LLM)" section under Integrations below.
llm:
  provider: ${LLM_PROVIDER:none} # none (off, default) | vertex | proxy | anthropic | stub (local development only)
  model-name: ${LLM_MODEL_NAME:} # Model id. Empty means gemini-2.5-flash for vertex/proxy; required for anthropic
  request-delay: ${LLM_REQUEST_DELAY:500ms} # Pause between one job's LLM calls (rate-limit mitigation); each job paces only its own
  vertex: # Hosted Vertex AI via ADC. Validated only when provider=vertex.
    project-id: ${VERTEX_PROJECT_ID:} # Required when provider=vertex
    location: ${VERTEX_LOCATION:europe-west2} # Required when provider=vertex
  proxy: # Internal LLM proxy speaking the native Gemini REST API. Validated only when provider=proxy.
    base-url: ${AI_PROXY_BASE_URL:} # Full URL including the /v1beta suffix; required when provider=proxy
    auth:
      basic-auth-token: ${AI_PROXY_BASIC_AUTH_TOKEN:} # Base64 user:password — deliver via a Secret
    timeout: ${AI_PROXY_TIMEOUT:20s} # Connect + read timeout per proxy call
  anthropic: # The Claude API. Validated only when provider=anthropic.
    api-key: ${ANTHROPIC_API_KEY:} # Claude API key; required when provider=anthropic — deliver via a Secret
    base-url: ${ANTHROPIC_BASE_URL:} # Optional; empty means the default Claude API endpoint
    timeout: ${ANTHROPIC_TIMEOUT:60s} # Connect + read timeout per call
    max-tokens: ${ANTHROPIC_MAX_TOKENS:16000} # Output cap per call, thinking included
  stub: # LOCAL DEVELOPMENT ONLY: canned responses that write synthetic data. Not in application.yaml on purpose.
    acknowledge-synthetic-data: false # Must be true when provider=stub or startup fails; set in a local override only

# Support Summary area: the /summary page and the /summary-data thread export.
# Full operator reference is in the "Support Summary" section under Integrations below.
summary-area:
  sanitisation: # Scrubbed from thread text before it reaches the page's classifier, the export or documentation analysis, and from the text documentation analysis stores (ADR-005)
    patterns: [] # Regexes; every match is removed
    exceptions: [] # Matches to keep, compared case-insensitively
  page: # On whenever llm.provider is not `none`; no switch of its own
    max-reasons: ${SUMMARY_MAX_REASONS:1000} # Per-ticket reasons fed to the summary model, spread across the window when there are more; sized for the 92-day window cap
    failure-retry-delay: ${SUMMARY_FAILURE_RETRY_DELAY:15m} # How long a failed refresh is shown before it is retried
  offline-export: # The offline analysis kit served next to the export; independent of llm.*
    analysis-bundle-path: ${OFFLINE_EXPORT_ANALYSIS_BUNDLE_PATH:classpath:placeholder-analysis-bundle.zip} # Zip (or directory to zip on the fly)

# Team groups: named sets of tenant teams the Support Summary page can be narrowed to (ADR-010).
# Full operator reference is in "Support Summary" → "Team groups" under Integrations below.
team-groups:
  display-name: ${TEAM_GROUPS_DISPLAY_NAME:Team group} # The noun the UI calls a group by, e.g. Domain, Tribe
  # attribute: department # Team attribute whose value names a team's group; unset (the default) means no groups and no selector

# Documentation analysis: classifies closed tickets against the documentation. Off by default.
# Full operator reference is in the "Documentation Analysis" section under Integrations below.
documentation-analysis:
  enabled: ${DOCUMENTATION_ANALYSIS_ENABLED:false} # Also needs llm.provider other than none
  target-input-tokens: ${DOCUMENTATION_ANALYSIS_TARGET_INPUT_TOKENS:150000} # Estimated size one classification call should stay within; a target, not the model's limit
  max-tickets-per-day: ${DOCUMENTATION_ANALYSIS_MAX_TICKETS_PER_DAY:500} # Distinct tickets attempted in any 24 hours; it does not limit model calls
  failure-retry-delay: ${DOCUMENTATION_ANALYSIS_FAILURE_RETRY_DELAY:24h} # Wait before a failed ticket is attempted again
  max-attempts: ${DOCUMENTATION_ANALYSIS_MAX_ATTEMPTS:3} # Failed attempts before a ticket waits for a prompt or setting change
  run-retry-delay: ${DOCUMENTATION_ANALYSIS_RUN_RETRY_DELAY:15m} # Wait before a run starts again after one stopped for anything but the daily limit
  call-timeout: ${DOCUMENTATION_ANALYSIS_CALL_TIMEOUT:5m} # Timeout of one model call, classification or (with context-mode routed) routing; the client does not retry it, the run does
  context-mode: ${DOCUMENTATION_ANALYSIS_CONTEXT_MODE:whole} # How pages are chosen for a ticket; whole: every page with every ticket, when the documentation fits in target-input-tokens; routed: only the pages of the areas a model call picks, when it does not
  routed: # Validated only when context-mode=routed
    max-areas-per-ticket: 2 # Areas the model may pick for one ticket
  source:
    type: ${DOCUMENTATION_ANALYSIS_SOURCE_TYPE:github} # Which source supplies the documentation: github
    github: # Validated only when source.type=github; credentials come from pr-review-tracking.github
      repository: ${DOCUMENTATION_ANALYSIS_SOURCE_GITHUB_REPOSITORY:} # owner/name; required when this source is selected
      branch: ${DOCUMENTATION_ANALYSIS_SOURCE_GITHUB_BRANCH:main}
      path: ${DOCUMENTATION_ANALYSIS_SOURCE_GITHUB_PATH:docs} # Directory holding the documentation; empty or . for the repository root
      file-extensions: [.md, .mdx]
      copy-location: /tmp/documentation-analysis
      max-copy-age: 24h # Fetch again when the copy is older
      max-copy-size: 50MB # A fetch that keeps more than this fails
      max-files: 5000 # A fetch that keeps more files than this fails
```

For deployment versatility across different secret delivery mechanisms, you can base64-encode the PEM file into a single line before storing it:

```bash
base64 < <pemfile> | tr -d '\n'
```

# Integrations
## Slack
Slack integration is essential for the Support Bot.
You have to create a Slack App for the Support Bot with the following manifest:
```yaml
# Feel free to adjust display_information
display_information:
  name: Core Support Bot
  description: Core Support Bot
  background_color: "#0040ff"
features:
  app_home:
    home_tab_enabled: true
    messages_tab_enabled: false
    messages_tab_read_only_enabled: true
  bot_user:
    display_name: Core Support Bot
    always_online: false
oauth_config:
  scopes:
    bot:
      - app_mentions:read
      - channels:history
      - chat:write
      - groups:history
      - reactions:read
      - reactions:write
      # User scopes are used for mapping users to teams
      - usergroups:read
      - users:read
      - users:read.email
settings:
  event_subscriptions:
    bot_events:
      - app_home_opened
      - app_mention
      - message.channels
      - message.groups
      - reaction_added
      - subteam_members_changed
  interactivity:
    is_enabled: true
  org_deploy_enabled: false
  socket_mode_enabled: true
  token_rotation_enabled: false
```

Use **`SLACK_TOKEN` = Bot User OAuth Token** (`xoxb-...`) from **OAuth & Permissions** after the app is installed to the workspace. An Incoming Webhooks–only setup (or a token whose scopes are just `incoming-webhook`) is not sufficient: on startup the service loads support team membership via Slack user groups and needs scopes such as **`usergroups:read`** (see manifest above). If you see `missing_scope` / `Needed: usergroups:read`, add the missing **Bot Token Scopes** in the Slack app, click **Reinstall to Workspace**, then update `SLACK_TOKEN` with the new `xoxb-` token.

## Kubernetes Cluster
Kubernetes cluster integration is used for scraping team to cloud group relations.
It requires ServiceAccount configuration depending on your scraping mode.
If you use Core Platform integration, these are the expected roles:
- Namespaces: read
- RoleBindings: read in all tenant namespaces

If you configure a generic kubernetes scraper, the required roles will depend on the configuration you provide.

## Google Cloud
You will need GCP integration in case you manage your organization members using Google Groups.
You will need
to create a GCP Service Account with [Groups Reader](https://support.google.com/a/answer/2405986?hl=en) role.

In GCP Service Accounts identified by emails, and they usually have a domain distinct from your organization domain.
In case you face problems assigning the [Groups Reader](https://support.google.com/a/answer/2405986?hl=en) role an email
outside your organization, you should try to create a Google Group under your domain,
assign the role to the newly created group and make the Service Account a member of the group.

> Note: Support Bot to GCP is purely server-to-server communication, meaning you don't need to configure domain-wide delegation.

## Azure Cloud
You will need Azure Cloud integration in case you manage your organization members using Microsoft Entra ID.
You will need to register an application with the following parameters:
1. Supported account types – `Accounts in this organizational directory only`
2. API Permissions:
2.1 `GroupMember.Read.All` with `Application` type
2.2 `User.ReadBasic.All` with `Application` type

You will also need
to create a secret for the registered application so that it can be used for authentication by Support Bot.

## Elevate Agent Connection

Support Bot can authenticate as an Elevate Agent Connection and keep a local copy of the products, journeys, and users it can access. Elevate issues two credential values: a client ID and a one-time client secret. The `ELEVATE_API_KEY` variable is accepted as an alias for the client secret because older Support Bot configuration refers to that credential as an API key.

Set these variables on the **API**:

| Variable | Description |
|----------|-------------|
| `ELEVATE_BASE_URL` | Elevate origin, such as `https://elevate.example.com`. Leave this and both credential values blank to disable the optional integration. |
| `ELEVATE_CLIENT_ID` | Agent Connection client ID issued by Elevate, normally prefixed with `esc_`. |
| `ELEVATE_CLIENT_SECRET` | One-time Agent Connection secret issued by Elevate. Store it in a Kubernetes Secret or another secret manager. |
| `ELEVATE_API_KEY` | Backward-compatible alias for `ELEVATE_CLIENT_SECRET`; used only when `ELEVATE_CLIENT_SECRET` is unset. |
| `ELEVATE_CONNECT_TIMEOUT` | Maximum time to establish each Elevate HTTP connection. Defaults to `5s`. |
| `ELEVATE_READ_TIMEOUT` | Maximum time to wait for each Elevate HTTP response. Defaults to `30s`. |
| `ELEVATE_MAX_INSIGHTS_PAGE_RESPONSE_BYTES` | Maximum streamed response size accepted for one Insights page. Defaults to 16 MiB (`16777216` bytes) and does not rely on `Content-Length`. |
| `ELEVATE_MAX_INSIGHTS_SNAPSHOT_RESPONSE_BYTES` | Maximum response bytes accepted cumulatively across all Insights pages and resources in one refresh. Defaults to 64 MiB (`67108864` bytes). |
| `ELEVATE_MAX_SERVER_RETRY_DELAY` | Longest `Retry-After` delay Support Bot will honor. Defaults to `1m`; a response asking it to wait longer fails the current operation instead of retrying early. |
| `ELEVATE_STATUS_INTERVAL` | Delay between authenticated status reports. Defaults to `1h`. |
| `ELEVATE_SYNC_INTERVAL` | Delay between complete Insights refreshes. Defaults to `12h`. |
| `ELEVATE_SYNC_TIMEOUT` | Maximum elapsed time allowed for one complete Insights fetch, including authentication, page requests, and retry delays. Defaults to `10m`. |
| `ELEVATE_MAX_PAGES_PER_RESOURCE` | Maximum pages accepted from each Insights collection during one sync. Defaults to `100` (up to 50,000 entities at Elevate's 500-item page limit). |
| `ELEVATE_MAX_TOTAL_ENTITIES` | Maximum products, journeys, and users held by one fetched snapshot in total. Defaults to `20000`. |
| `ELEVATE_MAX_MATERIALIZED_RELATIONSHIPS` | Maximum distinct journey-user links materialized by one snapshot. Defaults to `100000`. |
| `ELEVATE_SYNC_RETRY_BURST_ATTEMPTS` | Number of exponentially delayed failure retries before settling on the capped retry cadence. Defaults to `3` and is capped at `10`. |
| `ELEVATE_SYNC_RETRY_INITIAL_DELAY` | Delay before retrying a failed complete sync. Defaults to `30s` and doubles after each failure. |
| `ELEVATE_SYNC_RETRY_MAX_DELAY` | Maximum delay between complete sync attempts. Defaults to `5m`. |
| `ELEVATE_AGENT_NAME` | Name shown for this agent in Elevate. Defaults to `Support Bot`. |
| `SUPPORT_BOT_URL` | Public Support Bot URL reported to Elevate. Defaults to `UI_ORIGIN`, then `http://localhost:3000`. |
| `SUPPORT_BOT_VERSION` | Deployed Support Bot version reported to Elevate. The final API image defaults it from the build-time `P2P_VERSION`; a runtime environment value overrides that image default. Local runs default to `dev`. The Helm chart derives an explicit environment entry from `image.tag` and then `Chart.appVersion`; override it with `supportBotVersion` or a `SUPPORT_BOT_VERSION` entry in `.Values.env`. Kubernetes explicit environment entries take precedence over `envFrom`, so a Secret or ConfigMap referenced only through `envFrom` cannot override the chart-managed version. |

`ELEVATE_BASE_URL`, `ELEVATE_CLIENT_ID`, and one secret variable must be set together. Support Bot fails at startup when the configuration is incomplete or a URL or interval is invalid.

Each job gets a fresh OAuth client-credentials token. The status job reports the connection to Elevate. The sync job records its start before making a remote request, follows every page of the products, journeys, and users collections, then replaces the local snapshot in one transaction. Each HTTP attempt has finite connection and response timeouts, and the complete fetch has an elapsed-time limit. Transient transport, rate-limit, and selected server failures are retried up to three attempts. A valid `Retry-After` is honored up to `ELEVATE_MAX_SERVER_RETRY_DELAY` and within the remaining sync time; a longer delay ends the operation rather than retrying early. Failed complete syncs use exponential backoff for `ELEVATE_SYNC_RETRY_BURST_ATTEMPTS`, then remain on the capped `ELEVATE_SYNC_RETRY_MAX_DELAY` cadence until one succeeds; only success restores the normal `ELEVATE_SYNC_INTERVAL`. Per-page and cumulative response-byte limits, entity limits, and materialized-relationship limits bound one fetched snapshot; cursor cycles, cursor chains beyond the configured page limit, and journeys whose products are absent from the fetched product collection reject the refresh. Journey-user links whose user is missing or belongs to another product are retained as integrity evidence. A successful empty response clears the old snapshot. A failed or partial refresh preserves the last complete snapshot and records a sanitised failure for the status page.

The snapshot keeps each source JSON object while also normalising the fields and journey-user links used by the UI. Every successful replacement receives a new snapshot version. Paginated UI reads supply that version, so a refresh that lands between page requests is returned as a conflict instead of mixing two snapshots.

Substring search deliberately uses extension-free `LIKE` scans instead of `pg_trgm`, so migrations work in restricted database schemas; the snapshot limits bound the scanned dataset.

Leadership and support-engineer users can inspect the connection, last attempts, last successes, errors, and locally stored collections on the **Elevate** page under **Integrations**.

## Analysis (knowledge-gap LLM)

Support Bot can analyse closed support threads with an LLM to identify knowledge gaps
(the classification behind the Support Summary page below, also triggerable through
`POST /analysis/run`). The feature is off by default; enable it by selecting a
provider with `LLM_PROVIDER` (for example `LLM_PROVIDER=vertex`). The analysis prompt itself is stored in the database
(versioned, with one version per type marked in use) — there is no prompt file or environment
variable, and the UI only displays it.

`llm.provider` (`LLM_PROVIDER`) is the one switch for every LLM-backed feature — the analysis
run and the Support Summary page below turn on and off together. It names the single LLM client
built at startup:

- **`none`** (default) — both features off. No LLM client is created, no provider setting is
  validated, and `GET /analysis/enabled` / `GET /summary/enabled` report `false`.
- **`vertex`** — calls Vertex AI directly using Application Default Credentials. No credential is
  configured in the app: on GKE the pod's ServiceAccount must be correctly configured.
- **`proxy`** — sends native Gemini REST requests through an internal LLM proxy and
  authenticates with a static `Authorization: Basic <token>` header instead of cloud credentials.
  No GCP credential discovery happens in this mode, and there is no silent fallback between
  providers.
- **`anthropic`** — calls the Claude API directly with a Claude API key (`ANTHROPIC_API_KEY`),
  sent as the `x-api-key` header. `LLM_MODEL_NAME` must be set to a Claude model id (for example
  `claude-opus-5-5`): there is no default, and startup fails without one. Optionally point
  `ANTHROPIC_BASE_URL` at a gateway that speaks the Claude Messages API.
- **`stub`** — **local development only**: canned responses that write synthetic data, never for
  a deployed instance. Also requires `llm.stub.acknowledge-synthetic-data=true`. See
  [Running bot locally → Stub LLM provider](../README.md#6-stub-llm-provider-optional).

With a provider selected, configuration is validated at startup: only that provider's settings
are required, and the service fails fast naming the offending property (for example
`llm.proxy.base-url is required when llm.provider=proxy`). A value that is not one of the five
names also fails startup rather than silently meaning "off". With `none`, LLM settings are not
validated and cannot block startup.

There is one model for everything: switching the provider (say from `vertex` to `anthropic`)
moves the analysis run and the Support Summary page to the new model together. There is no
per-feature model choice.

### Environment variables

Set these on the **API**:

| Variable | Description |
|----------|-------------|
| `LLM_PROVIDER` | `none` (default), `vertex`, `proxy`, `anthropic` or `stub`. Turns the analysis run and the Support Summary page on together and picks the LLM client. Case-insensitive. |
| `LLM_MODEL_NAME` | Model id used by the Vertex, proxy and Anthropic providers. Defaults to `gemini-2.5-flash` for Vertex and proxy. **Required** for Anthropic (a Claude model id such as `claude-opus-5-5`). The stub ignores it and stamps summaries as `stub`. |
| `LLM_REQUEST_DELAY` | Pause between one job's LLM calls, to ease the load on the provider's rate limits. Each job paces only its own calls: while a [documentation analysis](#documentation-analysis) run is active alongside the analysis job, the provider can see up to twice the rate, and either job can cause the other's rate-limit failures. Default `500ms`. |
| `VERTEX_PROJECT_ID` | GCP project hosting Vertex AI. Required when `LLM_PROVIDER=vertex`. |
| `VERTEX_LOCATION` | Vertex AI region, e.g. `europe-west2`, or `global` for models served only there. Required when `LLM_PROVIDER=vertex`. |
| `AI_PROXY_BASE_URL` | Proxy base URL **including the `/v1beta` suffix**, e.g. `https://<proxy-host>/platform/google-vertex/proxy/v1beta`; the client appends `/models/<model>:generateContent`. Must be an absolute HTTP(S) URL without query or fragment; trailing slashes are stripped. Plain `http` is accepted for in-cluster proxies — note the Basic credential then travels unencrypted. Required when `LLM_PROVIDER=proxy`. |
| `AI_PROXY_BASIC_AUTH_TOKEN` | Base64-encoded `user:password` proxy credential, sent as `Authorization: Basic <token>`. |
| `AI_PROXY_TIMEOUT` | Connect and read timeout applied to each proxy HTTP call. |
| `ANTHROPIC_API_KEY` | Claude API key, sent as the `x-api-key` header. Required when `LLM_PROVIDER=anthropic`; deliver via a Secret. Never logged. |
| `ANTHROPIC_BASE_URL` | Optional. Base URL of the Claude API including the version path, e.g. `https://<gateway-host>/v1`; the client appends `/messages`. Empty (the default) means the Claude API's own endpoint. When set, must be an absolute HTTP(S) URL without query or fragment. |
| `ANTHROPIC_TIMEOUT` | Connect and read timeout applied to each Claude API call. Default `60s`, sized for the Support Summary call; must be positive. |
| `ANTHROPIC_MAX_TOKENS` | Cap on the tokens each Claude API call may generate. Default `16000`. On current Claude models thinking is on by default and counts towards this cap, so a low value can cut the Support Summary off mid-sentence. Must be positive. |
| `LLM_STUB_ACKNOWLEDGE_SYNTHETIC_DATA` | **Local development only** (see [Stub LLM provider](../README.md#6-stub-llm-provider-optional)). Required alongside `LLM_PROVIDER=stub`: confirms synthetic rows in `analysis` and `summary_snapshot` are acceptable. Relaxed-binding name for `llm.stub.acknowledge-synthetic-data`; not wired in the Helm chart. |
| `OFFLINE_EXPORT_ANALYSIS_BUNDLE_PATH` | Analysis bundle zip (or directory to zip on the fly) served by the summary-data download endpoint. Not an LLM setting: it belongs to the offline export (`summary-area.offline-export`), and the Helm chart sets it when `analysisBundle.enabled` is on. |

> **Migration note (`llm.provider`):** the five feature flags `ANALYSIS_PROMPT_ENABLED`,
> `SUMMARY_ENABLED`, `VERTEX_ENABLED`, `AI_PROXY_ENABLED` and `ANALYSIS_LLM_STUB_ENABLED` are
> gone, and so is the "exactly one provider" rule. The `analysis.*` prefix is now `llm.*`, and the
> bundle path moved out of it. Old names are silently ignored, so an upgraded deployment that still
> sets them comes up with the feature **off** — set `LLM_PROVIDER` explicitly when upgrading:
>
> | Before | After |
> |--------|-------|
> | `ANALYSIS_PROMPT_ENABLED=true` (Vertex by default) | `LLM_PROVIDER=vertex` |
> | `ANALYSIS_PROMPT_ENABLED=true`, `VERTEX_ENABLED=false`, `AI_PROXY_ENABLED=true` | `LLM_PROVIDER=proxy` |
> | `SUMMARY_ENABLED=true` | nothing — the page follows `LLM_PROVIDER` |
> | `ANALYSIS_MODEL_NAME`, `ANALYSIS_REQUEST_DELAY` | `LLM_MODEL_NAME`, `LLM_REQUEST_DELAY` |
> | `ANALYSIS_LLM_STUB_ENABLED=true`, `ANALYSIS_LLM_STUB_ACKNOWLEDGE_SYNTHETIC_DATA=true` | `LLM_PROVIDER=stub`, `LLM_STUB_ACKNOWLEDGE_SYNTHETIC_DATA=true` |
> | `ANALYSIS_BUNDLE_PATH` | `OFFLINE_EXPORT_ANALYSIS_BUNDLE_PATH` (set by the Helm chart when `analysisBundle.enabled` is on) |
> | `summary-data.sanitisation` (yaml, typically in a configmap) | `summary-area.sanitisation` — **must be moved**, or exports and prompts go unsanitised |
> | `summary.max-reasons`, `summary.failure-retry-delay` (yaml) | `summary-area.page.*`; the `SUMMARY_*` env names are unchanged |
>
> The `VERTEX_PROJECT_ID`, `VERTEX_LOCATION` and `AI_PROXY_*` settings keep their names. (This
> follows the earlier `VERTEX_MODEL_NAME` / `VERTEX_REQUEST_DELAY` → `ANALYSIS_*` rename; the
> names are not expected to move again.)

## Support Summary

The **Support Summary** page (`/summary`) breaks a date window's tickets down and adds an
LLM-written narrative. It reuses the analysis feature above: serving the page classifies the
window's closed-but-unclassified tickets (the same job `POST /analysis/run` runs), then asks the
model for the narrative. What the page shows is described in the user guides
([support engineer](../../../docs/user-guides/role-support-engineer.md#support-summary),
[leadership](../../../docs/user-guides/role-leadership.md#support-summary)); rolling back past
migration `V38`, re-running the classification by hand and how failed refreshes are retried are in
the [Support Summary runbook](../../../docs/runbooks/support-summary.md).

- **Enabling.** Off by default. The page has no switch of its own: it is on whenever
  `LLM_PROVIDER` is not `none`, because it is the only consumer of the classification that
  provider exists for. The summary prompt is stored in the database alongside the classification
  prompt (`analysis_prompt.type`, seeded by `V38`).
- **Windows.** Whole UTC calendar days, both ends inclusive. Default: the last 14 days ending
  yesterday (UTC). Maximum: 92 days (about one quarter); `GET /summary` rejects an inverted or
  longer window with `SUMMARY_WINDOW_INVALID`. The cap is there because the window's closed
  tickets are handed to the model in a single call, bounded by `SUMMARY_MAX_REASONS`. Longer
  windows need chunked (map-reduce) summarisation, which is a follow-up.
- **Roles.** The page, `GET /summary` and `GET /summary/prompt` are open to `LEADERSHIP` and
  `SUPPORT_ENGINEER`. `GET /summary/enabled` is open to any authenticated user so the sidebar can
  decide whether to show the entry. `/summary` is not support-engineer-only even though serving it
  starts the classification backfill: leadership must be able to view the page without holding the
  `/analysis/run` permission.
- **Cache.** Summaries are stored per window in `summary_snapshot`, keyed on the in-use
  classification and summary prompt versions plus a fingerprint of the window's tickets, their
  attribution (team, status, tags) and their classifications. A snapshot is regenerated when any of
  those change, and a snapshot that still has unclassified closed tickets — or whose last refresh
  failed — is retried after `SUMMARY_FAILURE_RETRY_DELAY`. Failed refreshes are remembered in
  process only; see the runbook for the single-replica trade-off.

### Team groups

A **team group** is a named set of tenant teams — a business *area*, *domain*, *tribe* or
*business unit* — that the page can be narrowed to, so its figures and narrative cover only that
group's tickets. The decision is recorded in [ADR-010](../../../docs/adr/adr-010-team-groups-for-support-summary.md).

Groups are built from a **team attribute**: every tenant team with the same value for it forms one
group, labelled with that value.

```yaml
team-groups:
  display-name: Domain # what the UI calls a group; defaults to "Team group"
  attribute: department # the team attribute whose value names a team's group
```

The attribute comes from the tenant team provider:

- **k8s-generic:** an entry under `config.attributes`, read from each team's resource with CEL (see
  the `teams-scraping` reference above).
- **static:** `attributes` on each listed team, e.g. `attributes: {department: Department A}`.

The core-platform provider has no attributes, so it has no groups.

- **Off by default.** With no `attribute` the selector is hidden and the page is unchanged.
- **Codes.** A group's code, used in shareable links, is its value in lowercase ASCII letters, digits
  and hyphens, at most 64 characters: `Data & Analytics` becomes `data-analytics`. Accents are
  removed first, and any other run of characters becomes one hyphen. So values that differ only in
  case, accents, or the spaces and punctuation between words share one group (`A&B` and `A B` do,
  `AB` and `A-B` don't), and the different spellings are logged at startup. A team whose value has
  no ASCII letters or digits joins no group, with a warning.
- **Current teams only.** Groups are built at startup from the teams fetched then. A team that is no
  longer fetched leaves its group, so its past tickets drop out of the group's summary, and a team
  that moves to another group takes its past tickets with it. Renaming a value changes the group's
  code, so old links fall back to every team.
- **Startup log.** One line gives the number of groups and how many tenant teams have a value. It is
  a warning when no team has one, which usually means a misspelled attribute name. A second line
  lists the teams that are in no group.
- **What narrowing does.** Every figure, the per-ticket reasons and the narrative are limited to
  tickets attributed to the group's teams. Tickets with no team or marked "Not a Tenant" belong to
  no group, so the groups' totals don't add up to the whole window's.
- **Classification follows the group.** Viewing a group classifies only the group's own tickets.
  Viewing every team classifies whatever in the window is still unclassified, including tickets no
  group shows (no team, "Not a Tenant", or a team in no group). A ticket already classified for the
  current prompt is not classified again.
- **Cache.** Each (window, group) has its own `summary_snapshot` row (`team_group`, `''` for the
  whole window), and its fingerprint covers only the group's tickets plus the group's definition —
  changing a group's members or label regenerates its narrative on the next visit.
- **Roles.** `GET /summary/team-groups` lists the groups for the page and is open to the same roles
  as `GET /summary`. `GET /summary?teamGroup=<code>` rejects an unknown code with
  `SUMMARY_TEAM_GROUP_UNKNOWN`.

### Environment variables

Set these on the **API**:

| Variable | Description |
|----------|-------------|
| `LLM_PROVIDER` | Turns the page on (any value other than `none`); see [Analysis](#analysis-knowledge-gap-llm) above. |
| `SUMMARY_MAX_REASONS` | Cap on the number of per-ticket reasons included in the report sent to the model, so a very wide window cannot overflow its context. Past the cap, the reasons are a sample spread evenly across the window (newest first), and the report tells the model so; the counts still cover every ticket. Default `1000`. Raising it makes the report larger and the call slower, so check it against `AI_PROXY_TIMEOUT` (or `ANTHROPIC_TIMEOUT`). |
| `SUMMARY_FAILURE_RETRY_DELAY` | How long a failed summary refresh is reported as an error before the next visit retries it. A change to the window's data or to the in-use summary prompt retries sooner. Default `15m`. |
| `TEAM_GROUPS_DISPLAY_NAME` | What the UI calls a [team group](#team-groups), e.g. `Domain` or `Tribe`. Default `Team group`. The attribute groups are built from is set in yaml (`team-groups.attribute`). |

## Documentation Analysis

Documentation analysis classifies a window's closed tickets against the documentation: whether the
documentation answers the question, does not cover it, or conflicts with support's answer, and
shows the results on the Documentation Analysis page (`/documentation-analysis`). What the page
shows is described in the user guides
([support engineer](../../../docs/user-guides/role-support-engineer.md#documentation-analysis),
[leadership](../../../docs/user-guides/role-leadership.md#documentation-analysis)); the GitHub
permission, timeouts, rate limits, run states and failure codes are in the
[Documentation Analysis runbook](../../../docs/runbooks/documentation-analysis.md).

- **Enabling.** Off by default. It is on when `documentation-analysis.enabled` is `true` and
  `LLM_PROVIDER` is not `none`. It has its own switch, unlike the Support Summary page, because it
  sends documentation to the LLM provider and costs more per ticket. Leave it off until the feature
  is released: turning it on shows the page, and every visit to it can start work that calls the
  LLM provider.
- **Model.** Each classification call asks for structured (JSON schema) output, so the configured
  model, and any gateway in front of it, must accept it. When the provider rejects a ticket's
  request, for example because it is over the model's real context window, the response format is
  refused or a content filter blocks it, the ticket records a failed attempt, `provider_rejected`,
  and is tried again after `failure-retry-delay`, up to `max-attempts`. Timeouts, rate limits,
  server errors and refused credentials are provider failures, not rejections. Classification calls,
  and with `context-mode: routed` the routing calls, go through a client of their own, built from
  the same provider settings as the shared one but with `call-timeout` as its timeout and no
  retries of its own; the shared client and its timeout are left as they are for the other
  features.
- **Sanitisation.** The `summary-area.sanitisation` patterns also apply here: to the thread before
  it is sent to the documentation source or the model, and to the question, answer summary,
  rationale and tags stored from the model's answer. `GET /documentation-analysis` applies them
  again to that stored text as it serves it, so a pattern added later covers earlier results too.
  Whatever they do not remove reaches the LLM provider and the database.
- **Validation.** While `enabled` is `false` the values are not checked, but a value that cannot
  be read as its type at all (`target-input-tokens: abc`, or `DOCUMENTATION_ANALYSIS_ENABLED` set to
  an empty string) still fails startup. When `enabled` is `true`, startup fails with a message
  naming the setting if a number or duration is not positive, `source.type` names no known source,
  `context-mode` names no known context mode, or the selected source or context mode lacks a
  setting it needs or has one in the wrong form. A context mode's own settings sit under its name,
  such as `routed`, and are checked only when it is selected and an LLM provider is set. The rest
  holds whether or not an LLM provider is set.
- **Units.** Give durations and sizes with a unit (`24h`, `15m`, `50MB`); the Helm chart's schema
  refuses a bare number.
- **Documentation source.** One source supplies the documentation, chosen by `source.type`. Each
  source has its settings under `source.<type>`, and only the selected one's are validated. The
  only source is `github`.
- **Window and roles.** `GET /documentation-analysis` takes the window rules of `GET /summary`:
  `from` and `to` default to the 14 days ending yesterday (UTC), and a window that ends before it
  starts or exceeds 92 days is rejected with `DOCUMENTATION_ANALYSIS_WINDOW_INVALID`. So is a
  window that ends after today (UTC) or starts before 2000-01-01. Serving it
  starts a run over the window when tickets are due, so it is open to `LEADERSHIP` and
  `SUPPORT_ENGINEER` only. `GET /documentation-analysis/enabled` is open to any authenticated user.

### Context mode

`context-mode` sets how pages are chosen for a ticket, whatever the source. Any value other than
`whole` or `routed` fails startup when the feature is enabled. Changing `context-mode` makes earlier
results stale, so their tickets are classified again.

- **`whole`**, the default: every page is sent with every ticket, in the order the source gives
  them, with no extra model call. The documentation as a whole has to fit in `target-input-tokens`
  less 10,000 tokens, a fixed reserve kept for the thread and the prompt. When its estimated size
  is more than that, the analysis reports the source as unavailable and classifies no ticket;
  switch to `routed`. A ticket whose thread takes the total over the target fails with
  `context_too_large`. Like other failures, it is tried again after `failure-retry-delay`, up to
  `max-attempts`, since the documentation may have shrunk by then. A thread that is over the
  target on its own, with the prompt, is not tried again until the prompt or a setting changes.
- **`routed`**: for documentation too large to send whole. Each ticket first gets a routing call to
  the model, given an index of the pages and the thread. It states the question, tags it, decides
  whether it is a documentation question at all, and picks up to `routed.max-areas-per-ticket`
  (default `2`) areas, most likely first. Only the pages of those areas and the pages that belong
  to no area are sent to the classification. A ticket that is not a documentation question is
  saved as `not_applicable` without the classification call. A ticket that no area covers is
  classified against the pages that belong to no area alone, or saved as `missing` without the
  classification call when there are none.
  The routing prompt is stored in `analysis_prompt` with the type `documentation_routing`;
  changing it or `routed.max-areas-per-ticket` makes earlier results stale.

With `routed` the documentation has to be arranged in areas. Each source decides how its pages are
grouped into areas, as its section below describes. Then:

- the source is unavailable when no page belongs to an area, or when the index, or the pages that
  belong to no area, are alone over `target-input-tokens` less the same 10,000-token reserve, since
  they are sent with every ticket;
- an area that, with those pages, is over that is logged as a warning when a run starts, since
  its tickets will fail with `area_too_large`. Like `context_too_large`, that failure is tried
  again after `failure-retry-delay`, since the area may have been split by then. So is a routing
  call whose index, thread and routing prompt are over `target-input-tokens`, unless the thread
  and the routing prompt alone are;
- the index lists each page of an area by its path, with the `title` and `description` of its YAML
  frontmatter, each put on one line and cut to 200 and 300 characters. A page without frontmatter,
  or without a `title` in it, is listed by its first Markdown heading. Frontmatter that is not valid
  YAML is ignored for that page, and a warning gives the count.

### Runs

A run classifies a window's due tickets one at a time, oldest first, with `llm.request-delay`
between tickets. One run is active at a time, on a lock and a thread of its own, so it can run
alongside the analysis job ([ADR-002](../../../docs/adr/adr-002-automated-analysis-workflow.md)).

- **Retries.** A call that fails at the provider (a timeout, a rate limit, a server, network or
  authentication error) is tried again after 5, 20 and 60 seconds, so a ticket makes at most four
  classification calls in a run. With `context-mode: routed`, each attempt makes the routing call
  first until it succeeds once for the ticket; the run's retries then reuse its answer and make only
  the classification call again, so a ticket makes at most five calls in a run. A run makes at most
  10 retries in all; after those, a failed call is recorded at once. The client makes no retries of
  its own. A ticket whose calls all fail records `provider_error`. Rejections (`provider_rejected`)
  are not retried within the run.
- **Calls.** `max-tickets-per-day` limits tickets, not calls: a run makes at most one call per
  ticket (two with `routed`) plus its 10 retries. A ticket counts towards the limit once its result
  or failed attempt is saved, the tickets of a run the provider stopped included.
- **Stops.** A run stops early, and no run starts again until `run-retry-delay` has passed, when:
  - five tickets in a row failed at the provider or were rejected by it. When all five were
    rejected, the run stops as the provider rejecting requests: that does not clear by waiting, so
    check the model, any gateway in front of it and the settings it refuses. Otherwise it stops as a
    provider outage. Either way the five keep their failed attempts, so they count towards
    `max-tickets-per-day` and wait `failure-retry-delay`, but each gets back the attempt the stop
    cost it, down to one: stops for the provider never use up a ticket's `max-attempts`;
  - Slack failed to return three threads in a row, or any thread by the end of the run. Nothing is
    recorded against those tickets;
  - the documentation could not be read, or the run failed unexpectedly.

  At `max-tickets-per-day` a run stops too, and none starts until the 24 hours allow more tickets.
- **Hold-off.** The time before which no run starts is kept in memory, so a restart clears it.
- **Failures that are not retried**, such as an empty thread or a thread over the target on its
  own, come back only when the ticket's `prompt_id` changes: when the classification prompt,
  `target-input-tokens`, `context-mode` or the documentation source's settings change.
- **Documentation changes.** A result is not made again when the documentation changes: the
  documentation's version is not part of `prompt_id`. A ticket classified `missing` stays `missing`
  after the page is added, and a result keeps citing a page that has since been renamed or removed.
  `GET /documentation-analysis` marks each result made against another version than the one the
  source holds now (`docsChanged`) and counts them. To classify a window again against the current
  documentation, change the classification prompt or one of the settings above.
- **Restarts.** A shutdown interrupts the run and keeps its lock, and the next startup resumes it.
  This assumes one API replica: an instance that starts up resumes the run without checking that
  the instance that held it has stopped.

### GitHub source

Reads the documentation from one GitHub repository. It needs `repository` (`owner/name`, using
letters, digits, `-`, `_` and `.`). The `branch` must not start with `-`, contain whitespace or
`..`, or have a part (between `/`) that starts with `.`; Git refuses such branch names too. The
`path` is the directory holding the documentation, relative to the repository root and without
`..`; leave it empty or set it to `.` for documentation at the root. Each of `file-extensions`
starts with `.`. `copy-location` is where the bot keeps its copy: an absolute path other than `/`.
The bot deletes the copies there that it no longer holds, so the directory must be used only by
this bot pod and not shared.

The bot creates `copy-location` readable by its own user alone. When the directory is already
there, startup fails unless the bot's user owns it and other users cannot open it (`chmod 700`).
A volume's mount point, such as the root of an `emptyDir` or a persistent volume, is usually owned
by `root`, so point `copy-location` at a subdirectory inside the volume, not at the mount point
itself (or `/tmp`). On a file system without POSIX permissions these checks are skipped.

When a fetch fails, the bot keeps using the copy it holds, however old, and waits before trying
again: 15 minutes, or `max-copy-age` when that is shorter. A fetch also fails when the repository
archive unpacks to more than 4 GiB in all, counting the files left out, when one archive entry's
headers exceed 1 MiB, or when the archive holds a sparse entry, which GitHub's archives never do.

Each file is a page, and the source gives its pages in path order. A page's area is the directory
directly under `path` that holds it; pages directly in `path` belong to no area. With
`context-mode: whole` the documentation need not be arranged in areas. With `routed` it must be:
put the pages in directories under `path`, one for each area, and keep few pages directly in
`path`, since those are sent with every ticket. A file whose path holds a quote, an angle bracket
or a control character, or whose directory directly under `path` has a blank name, is left out, and
a warning gives the count. When every file is left out, the analysis reports the source as
unavailable, saying that the file names are the cause. The pages are held in memory during a run,
up to `max-copy-size`.

GitHub credentials are read from `pr-review-tracking.github`
(see [PR review tracking](#pr-review-tracking)), whether or not PR tracking is enabled. When the
`enabled` setting is `true` with this source, with or without an LLM provider, startup fails,
naming the setting, unless that block holds usable credentials: a `token` with `auth-mode: token`,
or `app-id`, `installation-id` and `private-key-pem` with `auth-mode: app`. See
[Token permissions](#token-permissions) for what they need on the documentation repository.

There is one connection for both features, so:

- the documentation repository must be on the GitHub host that `api-base-url` names, the same as
  the tracked repositories;
- with `auth-mode: app`, the App installation that `installation-id` names must include the
  documentation repository;
- both features spend the same GitHub rate limit. A fetch costs one branch lookup and, when the
  branch has moved, one archive download.

### Environment variables

Set these on the **API**:

| Variable | Description |
|----------|-------------|
| `DOCUMENTATION_ANALYSIS_ENABLED` | `true` turns the feature on, together with an `LLM_PROVIDER` other than `none`. Default `false`. |
| `DOCUMENTATION_ANALYSIS_TARGET_INPUT_TOKENS` | Estimated size one classification call should stay within, thread and documentation included. A target, not the model's limit. Default `150000`. |
| `DOCUMENTATION_ANALYSIS_MAX_TICKETS_PER_DAY` | Distinct tickets attempted in any 24 hours. It limits tickets, not model calls: a ticket can take up to four calls in one run (five with `context-mode: routed`), and one attempted again within that time, after a prompt change or a retry, counts once. See [Runs](#runs) for what bounds the calls. Default `500`. |
| `DOCUMENTATION_ANALYSIS_FAILURE_RETRY_DELAY` | Wait before a failed ticket is attempted again. Default `24h`. |
| `DOCUMENTATION_ANALYSIS_MAX_ATTEMPTS` | Failed attempts before a ticket waits for a prompt or setting change. Default `3`. |
| `DOCUMENTATION_ANALYSIS_RUN_RETRY_DELAY` | Wait before a run starts again after one stopped for anything but the daily limit: an LLM provider or Slack outage, documentation that could not be read, or an unexpected error. Default `15m`. |
| `DOCUMENTATION_ANALYSIS_CALL_TIMEOUT` | Timeout of one model call of the analysis: a classification call, which carries the thread and documentation up to `target-input-tokens`, or with `context-mode: routed` a routing call. It replaces the provider's own timeout (`AI_PROXY_TIMEOUT` or `ANTHROPIC_TIMEOUT`) for these calls only; the Support Summary and the analysis job keep theirs. The Vertex AI client takes no timeout setting, so with `LLM_PROVIDER=vertex` this has no effect. Default `5m`. |
| `DOCUMENTATION_ANALYSIS_CONTEXT_MODE` | How pages are chosen for a ticket. Default `whole`: every page with every ticket, for documentation that fits in `target-input-tokens` less the 10,000 tokens kept for the thread and the prompt. `routed`: only the pages of the areas a routing call picks for each ticket, for documentation that does not. |
| `DOCUMENTATION_ANALYSIS_SOURCE_TYPE` | The documentation source. Default `github`, the only one. |
| `DOCUMENTATION_ANALYSIS_SOURCE_GITHUB_REPOSITORY` | The documentation repository, `owner/name`. Required with the GitHub source. |
| `DOCUMENTATION_ANALYSIS_SOURCE_GITHUB_BRANCH` | The branch to read. Default `main`. |
| `DOCUMENTATION_ANALYSIS_SOURCE_GITHUB_PATH` | The directory holding the documentation; empty or `.` for the repository root. Default `docs`. |

## Single Sign-On (SSO)

SSO is supported via Google, Azure AD, and Dex (OIDC) using the OAuth2 Authorisation Code flow that is faciliated by the API.
One or more providers can be enabled depending on what your organisation uses.
At least one provider must be configured. A provider is enabled when both its client ID and client secret are set.

**Default (product):** `security.oauth2.login-providers` is omitted or empty in `application.yaml`. The API then registers **every** fully configured IdP—Google, Azure AD, and/or Dex—and the login UI offers all of them. Use a non-empty `login-providers` list only when you intentionally want to hide some IdPs (see below).

### Environment variables

Set these on the **API**:

| Variable | Description                                                                                                                            |
|----------|----------------------------------------------------------------------------------------------------------------------------------------|
| `JWT_SECRET` | Signing key for JWTs. Must be at least 256 bits. **Required**  the app will fail to start if not set.                                  |
| `UI_ORIGIN` | Public UI base URL (scheme + host + port, no path), e.g. `https://support-bot-ui.example.com`. Drives `security.oauth2.redirect-uri` (default `${UI_ORIGIN:http://localhost:3000}/login`). **Must match the origin of `NEXTAUTH_URL` on the Next.js app** (same scheme, host, and port) or proxied OAuth returns HTTP 400. Outside local-like Spring profiles, the API **fails at startup** if `UI_ORIGIN` is unset or blank. See [UI origin contract](#ui-origin-contract) below. |
| `GOOGLE_CLIENT_ID` | Google OAuth2 client ID. Leave empty to disable Google SSO.                                                                            |
| `GOOGLE_CLIENT_SECRET` | Google OAuth2 client secret.                                                                                                           |
| `AZURE_CLIENT_ID` | Azure AD application (client) ID. Leave empty to disable Azure AD SSO.                                                                 |
| `AZURE_CLIENT_SECRET` | Azure AD client secret.                                                                                                                |
| `AZURE_TENANT_ID` | Azure AD directory (tenant) ID.                                                                                                        |
| `DEX_CLIENT_ID` | Dex OAuth2 client ID. Leave empty to disable Dex SSO.                                                                                     |
| `DEX_CLIENT_SECRET` | Dex OAuth2 client secret.                                                                                                              |
| `DEX_ISSUER_URI` | Dex OIDC issuer URI, for example `https://dex.example.com/dex`.                                                                         |
| `DEX_INTERNAL_BASE_URL` | Optional in-cluster base URL for server-to-server calls (`/token`, `/keys`, `/userinfo`). The `client_secret` is sent here, so use a trusted address — preferably the full svc FQDN, e.g. `http://dex.<namespace>.svc.cluster.local:5556`. If unset, `DEX_ISSUER_URI` is used for both browser and server-to-server. |
| `DEX_SCOPES` | Optional comma-separated scopes used for Dex login. Defaults to `openid,email,profile,groups`.                                            |

### Login provider allowlist (`security.oauth2.login-providers`)

Optional YAML list under `security.oauth2.login-providers` (values: `google`, `azure`, `dex`, case-insensitive).

- **Omitted or empty (default):** every provider with complete credentials is registered and shown on the login UI (multi-IdP).
- **Non-empty (e.g. `[dex]`):** only those OAuth2 registration ids are registered and advertised, even if other IdP env vars are set. Use this to offer **Dex-only** (or any subset) while keeping `GOOGLE_*` / `AZURE_*` in the environment for other purposes (for example Azure Cloud integration or shared secrets).

If the allowlist is non-empty but **no** registration is created (typo in the list, or a listed provider lacks full credentials), the API logs a **WARN** at startup and SSO via `/auth/oauth-url` is disabled until configuration is fixed.

Team membership still comes from `platform-integration` (static-user, Azure Graph, GCP, Slack, `jwt-groups` for Dex) — this setting only affects which OAuth flows the API exposes.

> Note: The `AZURE_*` variables above are shared between SSO (user login) and
> [Azure Cloud integration](#azure-cloud) (reading group memberships from Entra ID).
> A single Azure AD app registration is used for both.

Set this on the **UI**:

| Variable | Description |
|----------|-------------|
| `BACKEND_URL` | Internal URL of the API, e.g. `http://support-bot:8080`. Defaults to `http://localhost:8080`. Used by the server-side proxy. |
| `NEXTAUTH_URL` | Public URL of this Next.js app. Its **origin** must match **`UI_ORIGIN` on the API** so OAuth `redirect_uri` validation succeeds. |

### UI origin contract

The UI builds OAuth callbacks as `{origin of NEXTAUTH_URL}/api/oauth/callback/{provider}`. The API accepts that `redirect_uri` only if its **scheme + host + port** equals the origin parsed from `security.oauth2.redirect-uri` (by default `${UI_ORIGIN:http://localhost:3000}/login`, so the origin is `UI_ORIGIN`).

Use **one canonical public UI URL** everywhere:

1. Set **`NEXTAUTH_URL`** on the UI (e.g. `https://support.example.com` or `http://localhost:3000`).
2. Set **`UI_ORIGIN`** on the API to the **same origin** (no path), e.g. `https://support.example.com` or `http://localhost:3000`.

Avoid mixing `localhost` vs `127.0.0.1`, `http` vs `https`, or different ports between the two — mismatches produce **HTTP 400** on `/auth/oauth-url` and `/auth/oauth/exchange` for **all** UI-driven IdPs (Google, Azure, Dex).

For local development you can omit **`UI_ORIGIN`** when **every** activated Spring profile is either the implicit **`default`** profile or one of **`local`**, **`test`**, **`functionaltests`**, **`integrationtests`**, **`integrationtests-oidc`** (see `OAuthUiOriginStartupWarning` in the API). That includes plain `java -jar` with no `SPRING_PROFILES_ACTIVE` / `spring.profiles.active`, and cases where the property string and resolved profiles disagree (empty resolved profiles with no explicit property, or only `default`). If **any** non-local profile is active (e.g. `nft`, `production`), set **`UI_ORIGIN`** or the API fails at startup when it is unset or blank — **unless no OAuth2 login provider is fully configured**, in which case UI-driven SSO is disabled and **`UI_ORIGIN` is not required**.

When deploying with the repo **Helm chart** (`helm-chart/`), you can set **`publicWebOrigin`** once (scheme + host + port, no path): the chart appends **`UI_ORIGIN`** on the API deployment and **`NEXTAUTH_URL`** on the UI deployment from that value. Avoid also setting duplicate `UI_ORIGIN` / `NEXTAUTH_URL` entries in `env` / `ui.env` for the same pods.

### Google OAuth

Console: https://console.cloud.google.com/apis/credentials

1. Create Credentials > OAuth client ID > Web application
2. Add **authorized redirect URIs** that match what the **UI** sends (the Support Bot app starts OAuth from Next.js and passes this URI to Google). Use your UI origin from `NEXTAUTH_URL` (same scheme, host, and port — Google treats `localhost` and `127.0.0.1` as different):
   - `http://localhost:3000/api/oauth/callback/google`
   - `http://127.0.0.1:3000/api/oauth/callback/google` (if you open the app at `127.0.0.1`)
   - `https://<your-ui-domain>/api/oauth/callback/google` for production
3. Optionally also register the API’s Spring redirect if you use server-initiated OAuth without the UI path:
   - `http://localhost:8080/login/oauth2/code/google`
   - `https://<your-api-domain>/login/oauth2/code/google`
4. Copy the Client ID into `GOOGLE_CLIENT_ID`
5. Copy the Client Secret into `GOOGLE_CLIENT_SECRET`

If you see **Error 400: `redirect_uri_mismatch`**, the URI in Google Cloud Console does not **exactly** match the `redirect_uri` query parameter on the authorize request (including trailing slashes). Compare against the Network tab or add every host/port variant you use locally.

### Azure AD

Portal: https://portal.azure.com > Microsoft Entra ID > App registrations

1. New registration > name it > single tenant
2. Authentication > Add platform > Web > add redirect URIs (same pattern as Google — UI-driven login uses the Next.js callback):
   - `http://localhost:3000/api/oauth/callback/azure`
   - `http://127.0.0.1:3000/api/oauth/callback/azure` if needed
   - `https://<your-ui-domain>/api/oauth/callback/azure`
3. Optional API-only redirects:
   - `http://localhost:8080/login/oauth2/code/azure`
   - `https://<your-api-domain>/login/oauth2/code/azure`
4. Overview > copy the Application (client) ID into `AZURE_CLIENT_ID`
5. Overview > copy the Directory (tenant) ID into `AZURE_TENANT_ID`
6. Certificates & secrets > New client secret > copy the value into `AZURE_CLIENT_SECRET`
7. API permissions > Add > Microsoft Graph > Delegated:
   - `email`
   - `openid`
   - `profile`

> Note: For UI login, redirect URIs must match the **UI** origin (`NEXTAUTH_URL`) and path `/api/oauth/callback/{provider}`, not only the API’s `/login/oauth2/code/...` URLs.

### Dex (OIDC)

Dex docs: https://dexidp.io/

For local Dex setup in this repository, see [`dex/README.md`](../../../../dex/README.md).
For Kubernetes deployment values (platform chart), see [`api/k8s/dex/README.md`](../../../k8s/dex/README.md).

1. Create a Dex OAuth2 client for Support Bot.
2. Set:
   - `DEX_CLIENT_ID`
   - `DEX_CLIENT_SECRET`
   - `DEX_ISSUER_URI`
   - `DEX_INTERNAL_BASE_URL` (optional) — in-cluster URL for token/keys/userinfo. Use the full svc FQDN (`http://dex.<ns>.svc.cluster.local:5556`). If omitted, `DEX_ISSUER_URI` is used for server-to-server calls too.
3. Configure redirect URIs in Dex:
   - `http://localhost:8080/login/oauth2/code/dex`
   - `https://<your-api-domain>/login/oauth2/code/dex`
4. Ensure Dex is configured to return the claims Support Bot needs for login (`email` and `name`/`preferred_username`).
5. For **LDAP → Dex → JWT groups → tenant teams**, enable `platform-integration.jwt-groups` and map each LDAP group (`group-ref: "jwt:<group>"`) to a `team-code` (see the `jwt-groups` block under `platform-integration` earlier in this document).

> Note: Dex can be enabled alongside Google and Azure. By default (`login-providers` omitted or empty), the login screen lists **every** fully configured provider. When `login-providers` is non-empty, only those registration ids are shown.

#### Troubleshooting (Dex / OAuth / LDAP)

| Symptom | What to check |
|--------|----------------|
| **`redirect_uri` / unregistered redirect** | Dex `staticClients.redirectURIs` must list both API callbacks (`/login/oauth2/code/dex`) and UI callbacks (`/api/oauth/callback/dex` on the UI origin). Match scheme, host, and port exactly. |
| **`user_not_allowed`** | `security.allow-list` (`ALLOWED_EMAILS` / `ALLOWED_DOMAINS`) must include the user’s email or domain (e.g. LDAP users under `@supportbot.local`). |
| **Missing or wrong teams after LDAP login** | Dex must emit the configured claim (default `groups`). `jwt-groups.mappings[].group-ref` (`jwt:<group>`) must match those strings (case-insensitive); the deprecated `claim-values` form honours only its first entry. `team-code` must match a platform team. Only the **`dex`** registration uses `jwt-groups`; Google/Azure direct clients use static-user / Azure / GCP only. |

Full operational order and integration sequencing: [auth Dex/LDAP runbook](../../../../docs/runbooks/auth-dex-ldap.md).

## PR review tracking

`pr-review-tracking` detects PR/MR links posted in support threads and manages
their lifecycle: SLA tracking, escalation to the owning team, and ticket
auto-close. The **end-user** view of the feature — what it does and how it shows
up in Slack and the dashboard — is documented in the
[PR tracking user guide](../../../docs/user-guides/pr-tracking.md). This section
is the **operator** reference: how to wire it up.

All settings live under `pr-review-tracking` in `application.yaml`. Validation
runs at startup and **fails fast** on a bad config — a misconfigured block stops
the app from starting rather than failing silently at runtime.

### Global settings

```yaml
pr-review-tracking:
  enabled: true                            # master feature flag (default: false)
  poll-cron: "0 0 9-18 * * 1-5"            # lifecycle poller schedule (default: business hours, Mon–Fri UTC)
  pr-emoji: pr                             # Slack reaction added to the ticket's top-level message when a PR is tracked (default: pr)
  outcome-emojis:                          # optional; replaces pr-emoji once every tracked PR on the ticket has resolved
    merged: pr-merged                      # merged or approved and ready to merge, and any ticket with several PRs (unset: keep pr-emoji)
    closed: pr-closed                      # the ticket's only PR closed without merging (unset: keep pr-emoji)
  tags: [PR]                               # tag code(s) from enums.tags, applied when the bot auto-closes the ticket
  impact: Information Request              # impact code from enums.impacts, applied on auto-close
  duration-unit: days                      # optional; how bare SLA numbers are read: hours | days | weeks (default: days)
  sla-discovery:
    cache: PT24H                           # optional; TTL for in-repo SLA files and GitLab group/branch lookups (default: PT24H)

  github:                                  # required if any repo uses provider: github, or documentation analysis uses its GitHub source
    api-base-url: ${GITHUB_API_BASE_URL:https://api.github.com}
    auth-mode:    ${GITHUB_AUTH_MODE:token}      # token | app (default: token)
    token:        ${GITHUB_TOKEN:}               # PAT — required when auth-mode=token
    app-id:           ${GITHUB_APP_ID:}          # GitHub App fields — required when auth-mode=app
    installation-id:  ${GITHUB_APP_INSTALLATION_ID:}
    private-key-pem:  ${GITHUB_APP_PRIVATE_KEY_PEM:}   # raw PEM or base64-encoded PEM

  gitlab:                                  # required only if any repo uses provider: gitlab
    api-base-url: ${GITLAB_API_BASE_URL:https://gitlab.com/api/v4}   # must include /api/v4, no trailing slash
    token:        ${GITLAB_TOKEN:}

  repositories:                            # at least one entry is required when enabled
    - name: my-org/my-repo
      owning-team: support-team
      sla:
        default: 48h
```

| Key | Required | Default | Description |
|-----|----------|---------|-------------|
| `enabled` | — | `false` | Master feature flag. When false, no PR-tracking beans, schedulers, or REST endpoints are created. |
| `poll-cron` | when enabled | `0 0 9-18 * * 1-5` | Spring cron expression for the lifecycle poller. |
| `pr-emoji` | — | `pr` | Slack reaction added to the ticket's top-level message when a PR is tracked, even if the link was posted in a reply. Must already exist in the workspace. |
| `outcome-emojis.merged` | — | — | Slack reaction that replaces `pr-emoji` when the ticket's PR was merged, or approved and ready to merge, and for any ticket with several tracked PRs once they are all done. Unset keeps `pr-emoji`. See [Outcome emojis](#outcome-emojis). |
| `outcome-emojis.closed` | — | — | Slack reaction that replaces `pr-emoji` when the ticket's only tracked PR was closed without merging. Unset keeps `pr-emoji`. See [Outcome emojis](#outcome-emojis). |
| `tags` | when enabled | — | One or more codes from `enums.tags`, applied to the ticket on auto-close. |
| `impact` | when enabled | — | A code from `enums.impacts`, applied to the ticket on auto-close. |
| `duration-unit` | — | `days` | How a bare numeric SLA value is interpreted: `hours`, `days`, or `weeks`. |
| `sla-discovery.cache` | — | `PT24H` | TTL (ISO-8601 duration) for cached in-repo SLA files and GitLab group-membership / default-branch lookups. |
| `github` | when any GitHub repo, or documentation analysis uses the GitHub source | — | GitHub connection block (see [Token permissions](#token-permissions)). Documentation analysis reads its credentials from here too, whether or not PR tracking is enabled; see [GitHub source](#github-source). |
| `gitlab` | when any GitLab repo | — | GitLab connection block (see [Token permissions](#token-permissions)). |
| `repositories` | when enabled | — | Repositories to watch; at least one entry. See [Per-repository configuration](#per-repository-configuration). |

### Outcome emojis

By default the `pr-emoji` reaction stays on the ticket's query message after the PR resolves. Set
`outcome-emojis` to have the bot replace it with an emoji for how things ended:

- `merged` is used when the PR is merged. For repositories without `requires-codeowners`, tracking
  ends once the PR is approved and ready to merge, so `merged` appears at that point. For
  `requires-codeowners` repositories it appears when the PR is actually merged.
- `closed` is used when the PR is closed without merging.

The ticket's query message normally keeps a single PR emoji. When a ticket has several tracked PRs, `pr-emoji`
stays until none of them are still active, and then becomes `merged`. Outcomes aren't tracked per PR,
so a ticket with several PRs always shows `merged`, even if some or all of them were closed without
merging. If a new PR is tracked on the ticket later, `pr-emoji` is added back and, once it's on, the
outcome emoji is removed.

The bot adds the outcome emoji before it removes `pr-emoji`. If the add fails (for example, the emoji
doesn't exist in the workspace), `pr-emoji` stays and the failure is logged. If removing `pr-emoji`
fails after the outcome emoji was added, both stay on the message. The swap runs after the ticket
auto-close, never blocks it, and still runs if the auto-close fails; a failed swap is not retried.

Both emojis must already exist in the workspace and use the bare name without surrounding colons
(skin-tone variants such as `thumbsup::skin-tone-2` are fine). When either is set, they must differ from `pr-emoji` and
from the ticket reactions on the same message (the `slack.ticket.*-reaction` settings), and
`pr-emoji` itself must not be one of those ticket reactions, because the swap
removes it. The bot refuses to start otherwise. No extra Slack scopes are needed beyond the
`reactions:write` the bot already uses.

The bot only clears the outcome emojis that are configured now. If you rename or remove one, tickets
that already show the old emoji keep it.

### Token permissions

The bot only ever **reads** from the provider — it never writes to PRs/MRs.
Grant the minimum read scopes:

**GitHub** (`github` block):

These are what PR tracking needs. When documentation analysis uses the
[GitHub source](#github-source), the same credentials also need **Contents: Read** and
**Metadata: Read** on the documentation repository (classic PAT: `repo` for a private
repository; nothing more for a public one). Documentation analysis needs no other
permission, so with PR tracking off those two on the documentation repository are enough.

- **`auth-mode: token`** (a Personal Access Token in `github.token`):
  - Classic PAT: `repo` (read PRs, reviews, and file contents on **private**
    repos — omit only if every tracked repo is public) and `read:org`
    (organization membership read — see the note below).
  - Fine-grained PAT: repository permissions **Pull requests: Read**,
    **Contents: Read**, **Metadata: Read**; organization permission
    **Members: Read** (organization membership read — see the note below).
- **`auth-mode: app`** (a GitHub App via `app-id` / `installation-id` /
  `private-key-pem`): the same permissions as the fine-grained PAT above —
  **Pull requests: Read**, **Contents: Read**, **Metadata: Read**, plus
  **Members: Read** (org) for the membership read below.

**Organization membership read** — `read:org` (classic) / **Members: Read**
(fine-grained, App) — is needed only when the bot has to resolve a GitHub
**team**:

- a repo sets `github-team-slug`, so the team's members' reviews count toward the
  SLA; or
- a `requires-codeowners` repo has a **team** (not just individuals) listed in its
  `CODEOWNERS`, so the bot can name that team in the "chase the code owner"
  detected message.

It is **optional** otherwise, and the bot fails open without it: detection and the
code-owner gate still work — individual code owners and the GraphQL
`reviewDecision` are read without org access, and a team code owner is simply
**omitted** from the chase list rather than dropping the PR. Caveat: a
**fine-grained PAT** can still be denied team reads over GitHub's GraphQL API even
with **Members: Read** granted; if a team code owner won't appear, use a classic
PAT with `read:org` or a GitHub App.

**GitLab** (`gitlab` block — a Personal, Group, or Project access token, sent as
the `PRIVATE-TOKEN` header). GitLab supports two permission models; use whichever
your instance offers.

*Classic token scopes* (available on all GitLab versions):

- Scope **`read_api`**.
- The token's identity needs at least the **Reporter** role on every tracked
  project (to read merge requests, approvals, diffs, and repository files).
- Only when a repo sets `gitlab-group-path` does the
  token additionally need at least the **Reporter** role on the referenced
  group(s), so it can list their members (including inherited and invited-group
  members — see
  [Team and group membership resolution](#team-and-group-membership-resolution)).
  Repos that don't set it need no group-level access.

*Fine-grained (granular) permissions* — GitLab's
[fine-grained personal access tokens](https://docs.gitlab.com/auth/tokens/fine_grained_access_tokens/),
introduced as a beta in **GitLab 18.10**. Instead of `read_api`, grant these
read-only resource permissions (the exact set below is a verified working token):

| Permission (resource: action)        | Required                          | Used for                                                                 |
|--------------------------------------|-----------------------------------|--------------------------------------------------------------------------|
| **Repository: Read**                 | yes                               | Read the in-repo SLA file and project metadata (default branch).         |
| **Merge Request: Read**              | yes                               | Read MR details and the MR diff (changed-file matching for path filters). |
| **Approval Setting: Read**           | yes                               | Read the MR's approval configuration.                                     |
| **Merge Request Approval Rule: Read**| yes                               | Read the MR's approval state (who has approved).                          |
| **Group: Read**                      | if `gitlab-group-path` set         | Access the reviewer group.                                              |
| **Member: Read**                     | if `gitlab-group-path` set         | List the reviewer group's members (incl. inherited / invited — see [resolution](#team-and-group-membership-resolution)). |

Note that fine-grained PATs are still rolling out (~75% REST API coverage at
beta), so on older instances or for full coverage the classic `read_api` scope
above is the safe choice.

For self-hosted instances (either model), point `gitlab.api-base-url` (globally
or per-repo) at that instance's `/api/v4` endpoint and issue the token there.

Author admission (`exclude-author-teams`) needs **no** provider scopes on either
side: it resolves team membership through the bot's platform teams (your Slack/IdP
groups, keyed by email), not the VCS provider — see [Author admission](#author-admission).

### Per-repository configuration

Each entry under `repositories` is either **SLA-tracked** (has an `sla` block)
or **no-SLA** (has a `paths` list) — never both. No-SLA repos track only PRs/MRs
touching the listed paths and never escalate.

| Key | Required | Applies to | Description |
|-----|----------|------------|-------------|
| `name` | yes | both | `org/repo` (GitHub) or `group/project` / nested `group/subgroup/project` (GitLab). Unique, case-insensitive. |
| `owning-team` | yes | both | Code from `enums.escalation-teams`; chased when the SLA is breached. |
| `provider` | — | both | `github` (default) or `gitlab`. |
| `github-team-slug` | — | GitHub only | Team whose members' reviews count as a qualifying review. Falls back to the PR's requested team reviewers when omitted. On a `requires-codeowners` repo, this is also the field the bot compares pending code owners against for the maintaining-team carve-out — see [Code-owner merge gate](#code-owner-merge-gate-requires-codeowners). |
| `gitlab-group-path` | — | GitLab only | Reviewer group whose members' approvals count (see [Approver validation and CODEOWNERS](#approver-validation-and-codeowners)). On a `requires-codeowners` repo, this doubles as the maintaining-team carve-out comparison — see [Code-owner merge gate](#code-owner-merge-gate-requires-codeowners). |
| `requires-codeowners` | — | both | `false` (default) / `true`. When `true`, gate the merge on **code-owner** approval read from the provider, and chase the code owner before the SLA clock starts. See [Code-owner merge gate](#code-owner-merge-gate-requires-codeowners). |
| `exclude-author-teams` | — | both | Author admission deny-list: when non-empty, a PR/MR is **skipped** if the Slack user who posted the link belongs to one of these platform teams. Values are platform team codes (same vocabulary as `owning-team`). See [Author admission](#author-admission). |
| `sla` | one of `sla`/`paths` | both | SLA block — see below. |
| `paths` | one of `sla`/`paths` | both | Glob list; a no-SLA repo tracks only PRs/MRs touching these paths. |
| `gitlab` | — | GitLab only | Per-repo `api-base-url` / `token` override of the global `gitlab` block. |
| `messages` | — | both | Per-event Slack copy overrides — see [Customising the Slack messages](#customising-the-slack-messages). |

The `sla` block has:

- `default` — a duration like `48h` or `7d`. Required unless `file` is set.
- `file` — path to an in-repo SLA file; `default` is the fallback when the file
  is missing or invalid.
- `overrides` — optional list of `{ path, sla }` for path-specific SLAs.

**GitHub, fixed SLA:**

```yaml
repositories:
  - name: my-org/my-repo
    # provider: github                    # implicit default
    owning-team: support-team
    github-team-slug: support-reviewers    # optional; falls back to the PR's requested teams
    exclude-author-teams: [platform-team]  # optional; skip PRs whose Slack poster is in one of these platform teams
    sla:
      default: 48h
      overrides:                           # optional, path-specific
        - path: infra/**
          sla: 7d
```

**GitHub, SLA discovered from a file in the repo:**

```yaml
  - name: my-org/my-repo
    owning-team: support-team
    sla:
      file: .pr-sla.yaml
      default: 48h                         # fallback when the file is missing or invalid
```

**GitLab on gitlab.com:**

```yaml
  - name: my-group/my-project
    provider: gitlab
    owning-team: support-team
    gitlab-group-path: my-group/reviewers  # optional; approvals by this group's members count
    exclude-author-teams: [platform-team]  # optional; skip MRs whose Slack poster is in one of these platform teams
    sla:
      default: 48h
```

**GitLab self-hosted, with a per-repo connection override:**

```yaml
  - name: platform/infra/cluster-config    # nested groups are supported
    provider: gitlab
    owning-team: support-team
    gitlab-group-path: platform/reviewers
    gitlab:
      api-base-url: https://gitlab.internal.example.com/api/v4
      token:        ${GITLAB_INTERNAL_TOKEN}
    sla:
      file: .pr-sla.yaml
      default: 7d
```

**No-SLA, path-scoped (works for either provider):**

```yaml
  - name: my-org/no-sla-repo
    owning-team: support-team
    paths:
      - infra/**
      - rbac/**
```

#### Approver validation and CODEOWNERS

This is how the bot decides whose review counts toward an approval:

- **GitHub** — `github-team-slug` selects the team whose members' reviews count.
  When omitted, the bot falls back to the PR's requested team reviewers; if none
  were requested, any review counts.
- **GitLab** — `gitlab-group-path` plays the same role: only approvals by
  members of that group (including inherited and invited-group members — see
  [Team and group membership resolution](#team-and-group-membership-resolution))
  count as a qualifying review.

`gitlab-group-path` is **optional**. When it is omitted, the bot accepts **any**
approval GitLab records on the MR. Omit it when your organisation already
controls who may approve through GitLab's own rules — e.g. **CODEOWNERS** or
required-approval rules — so that GitLab stays the single source of truth for
approval validity and the bot simply mirrors it. Set `gitlab-group-path` only
when you additionally want the bot to restrict qualifying approvals to a
specific reviewer group.

#### Code-owner merge gate (`requires-codeowners`)

Set `requires-codeowners: true` on a repo whose merges are gated on **code-owner**
approval. It changes *who* gets named as the chase target during review and adds
a second, merge-phase SLA clock once the code owners are satisfied:

1. **At detection** the PR is reported as waiting on its **code owners** (named,
   where the provider lists them), and the review-phase SLA clock is **held** —
   the PR sits in `OPEN` with no live deadline, same as a repo with no `sla`
   configured at all. This is the default and applies to almost every
   `requires-codeowners` repo: a PR that's still legitimately waiting on an
   owner is never escalated for being "slow".

   **The one carve-out:** if the code owners the provider still lists as
   outstanding on the PR are themselves the repo's configured maintaining team
   — confirmed by matching them against `github-team-slug` (GitHub) or
   `gitlab-group-path` (GitLab), see below — the detected message reads like a
   normal SLA'd repo instead of naming someone to "chase", and the PR gets a
   real review-phase deadline from the repo's `sla` block. If that deadline
   passes, it escalates to the owning team (`ESCALATED`) exactly like a normal
   repo. This only fires when the overlap can be positively confirmed at
   detection time; a repo with no `github-team-slug` / `gitlab-group-path`
   configured, or whose code owners are genuinely a different team, always gets
   the default held-clock behaviour above, regardless of whether `sla` is set.
2. **When the code owners have approved and the PR is mergeable**, it moves to
   `AWAITING_MERGE` (from `OPEN`, `CHANGES_REQUESTED`, or `ESCALATED` — a
   codeowner repo's verdict is never `APPROVED`, so that source state is
   unreachable here), a merge-phase SLA clock **starts**, and the chase
   switches to the **owning team to merge**.
3. **If the merge deadline passes**, it becomes `MERGE_ESCALATED` (owning team
   escalated again — reusing the still-open escalation from a review-phase
   breach, if there was one, rather than paging the team a second time for the
   same PR). The ticket closes **only when the provider reports the PR
   merged** — never on "mergeable" alone.

The end-user view of these states is in the
[PR tracking user guide](../../../docs/user-guides/pr-tracking.md#code-owner-repositories).

**Repository prerequisites (these are not optional).** The bot never reads or
parses the `CODEOWNERS` file or matches paths itself — it mirrors the *provider's*
code-owner verdict. That verdict is only meaningful if the repo is actually
configured for code owners, so each tracked code-owner repo must have **both**:

1. **A `CODEOWNERS` file** (`.github/CODEOWNERS`, repo-root `CODEOWNERS`, or
   `docs/CODEOWNERS`), with owners who have **write** access to the repo.
2. **Branch protection that requires review from Code Owners** on the default
   branch (GitHub: "Require review from Code Owners" on the branch-protection rule
   *or* a ruleset with `require_code_owner_review`; GitLab: Code Owner approval
   required on the protected branch).

Without (2), the provider treats code owners as ordinary suggested reviewers and
its signals never reflect code-owner status — the gate silently becomes a no-op.

**How the verdict is sourced, per provider:**

- **GitHub** — a GraphQL query reads `reviewDecision` (`APPROVED` ⟹ all required
  code owners have approved) and the `reviewRequests` whose `asCodeOwner` is true
  (the owners still owed a review — the chase list). When the query succeeds but
  returns **no** `reviewDecision`, GitHub requires no code-owner review for that
  PR's changed paths (nothing code-owned was touched): the gate doesn't apply, so
  the PR **advances straight to the merge phase** rather than waiting on a code
  owner. A *failed* query is treated as unresolved — the PR keeps waiting and the
  poll retries — so a transient GraphQL error never advances a PR by mistake.
  (This is deliberately unlike GitLab, which fails *closed* on its analogous "no
  `code_owner` rule" case — see below.) The gate and **individual** code owners
  need no extra token scope beyond the **Pull requests: Read** / `repo` already
  required, and the bot makes **no** branch-protection API call. The GraphQL call
  is issued **only** for `requires-codeowners` repos, so other repos pay nothing.
  The one exception: naming a **team** code owner in the chase list reads the team,
  which needs organization membership read — see
  [Token permissions](#token-permissions). Without it the gate and individual
  owners are unaffected; the team is just omitted from the message.
- **GitLab** — the MR's `approval_state` `code_owner` rules. Only rules that
  actually require an approval gate (`approvals_required >= 1`); a rule with
  `approvals_required = 0` is `approved` with zero approvals (a vacuously-satisfied
  section) and is ignored, so the gate can't open on it. Of the gating rules,
  `approved` = satisfied and each unapproved rule's `eligible_approvers` = chase
  list. **GitLab Code Owners is a Premium/Ultimate feature** — on instances/plans
  without it (or when the target branch doesn't require code-owner approval) there
  is no gating `code_owner` rule, and the gate fails **closed**, *not* open: the
  MR is held in `OPEN` indefinitely — no merge clock, no escalation — and closes
  only when the MR is actually merged/closed. Do **not** enable
  `requires-codeowners` on such a repo; validate against a real MR first.

**SLA.** The merge clock (`AWAITING_MERGE` → `MERGE_ESCALATED`) always uses the
repo's configured `sla` once the code owners approve. The review clock (`OPEN` →
`ESCALATED`) uses the same `sla` block, but **only** in the maintaining-team
carve-out above — every other `requires-codeowners` repo never gets a review
deadline and so never reaches `ESCALATED`, regardless of whether `sla` is
configured. A `requires-codeowners` repo with **no** `sla` block never starts
either clock and so never reaches `ESCALATED` or `MERGE_ESCALATED`.

`requires-codeowners` is otherwise independent of `gitlab-group-path` /
`github-team-slug` (which primarily restrict *whose* review counts toward the
non-codeowner SLA path) — you can use either, both, or neither. The
maintaining-team carve-out above is the one place a codeowner repo's behaviour
*does* depend on one of them being set: without it, the bot has nothing to
compare the pending code owners against and always falls back to the default
held-clock behaviour.

**Example — GitHub repo gated on code owners, external code owners (default):**

```yaml
  - name: my-org/codeowned-repo
    owning-team: support-team
    requires-codeowners: true              # chase the code owner; clock held until they approve
    sla:
      default: 48h                         # the *merge* clock once code owners have approved
```

No `github-team-slug` is set, so the maintaining-team carve-out never engages
here regardless of `sla` — this repo's code owners are assumed to be a separate
party from `support-team`, and the review phase is never escalated.

**Example — GitHub repo where the code owners *are* the maintaining team:**

```yaml
  - name: my-org/self-owned-repo
    owning-team: support-team
    requires-codeowners: true
    github-team-slug: support-team-gh      # the GitHub team CODEOWNERS names; matched against the
                                            # pending code owners to enable the carve-out below
    sla:
      default: 48h                         # drives BOTH the review clock (carve-out only) and the merge clock
```

Here `CODEOWNERS` names `my-org/support-team-gh` (or individual members of that
team) as the code owner. Because that matches `github-team-slug`, this repo's
review phase behaves like a normal SLA'd repo — a real deadline, the standard
"tracked" message, and an `ESCALATED` review-phase escalation to `support-team`
if nobody on that team reviews in time — instead of holding indefinitely.

#### Author admission

`exclude-author-teams` gates **whether a PR/MR is tracked at all**, based on the
**Slack user who posted the link** — distinct from approver validation above,
which decides whose *review* counts. When the list is non-empty the bot **skips**
a PR if the poster belongs to at least one of the listed teams (**any-of**);
the skip happens *before* any tracking record, Slack reaction, in-thread
notification, or escalation is created. This applies to SLA and no-SLA repos
alike. When the list is empty (the default) every PR is tracked, exactly as
without the setting.

Entries are **platform team codes** — the same codes used for `owning-team` and
configured under `enums.escalation-teams`. The bot takes the poster's
**Slack-profile email** and matches it against the platform team's members — the
same mechanism that powers ticket team suggestions. Because membership is resolved
through the platform teams (not the VCS provider), the gate is fully
provider-agnostic and needs **no** GitHub/GitLab org-membership token scopes.

**Where membership comes from.** Each platform team (configured under
`platform-integration.teams-scraping`) names a `group-ref`, and its roster is
resolved from the matching identity source — a **Slack usergroup** (`slack:`),
**Google Cloud Identity** (`google:`), **Azure AD** (`azure:`), or the **static**
member map — then reduced to a set of emails. (For a `slack:` group-ref the bot
enumerates the usergroup and looks up each member's Slack-profile email.) At match
time the poster's own Slack-profile email is checked against that set.

> **Membership comes from the *platform team's* `group-ref`, not the escalation
> team's mention group.** A team code appears in two places: under
> `enums.escalation-teams` (where `group-ref: "slack:…"` is the usergroup the bot
> *@-mentions*) and under `platform-integration.teams-scraping` (where the team's
> `group-ref` defines its **roster**). The gate uses the roster. So for
> `exclude-author-teams: [wow]` to match, the *platform* team `wow` must have a
> roster `group-ref` that resolves to the poster — point it at a Slack usergroup
> (`group-ref: "slack:S08948NBMED"`), a Google/Azure group, or the static map.
>
> **`jwt:` groups are the exception:** their membership is known only per
> authenticated request (via the user's token), so they can't be enumerated at
> PR-detection time — a `jwt:`-backed team resolves to empty and the gate falls open
> (tracks).

> The identity checked is the Slack user who *posted* the PR link in the support
> channel — not the VCS author of the PR. In the support flow these are usually the
> same person, but a teammate reposting someone else's PR is admitted/skipped on
> *their own* team membership.

The gate **fails open**: it skips a PR only when the poster's team membership
resolved and one of their teams is excluded. If the poster has no resolvable Slack
email, or the lookup fails, the PR is tracked anyway and a warning is logged — a
transient lookup failure never silently drops a legitimate PR. When first rolling
this out, confirm via the logs that the gate is admitting/skipping as you expect.

#### Team and group membership resolution

The reviewer team (`github-team-slug` / `gitlab-group-path`) resolves a team/group
reference to a set of member logins — and the two providers expand **nested** teams
in **opposite directions**. This decides which team/group you should name. (Author
admission does **not** use this mechanism: `exclude-author-teams` resolves via
platform-team membership — see [Author admission](#author-admission).)

**GitHub** — members come from the team slug via the org Teams API, which
**includes the members of child (nested) teams**. Naming a *parent* team captures
everyone in the teams beneath it; naming a child team does **not** pull in the
parent's members.

Org `acme`, nested teams `A ▸ B ▸ C` and standalone `D`; direct members
`alice→A`, `bob→B`, `carol→C`, `dave→D`:

| Team named | Resolves to       |
|------------|-------------------|
| `A`        | alice, bob, carol |
| `B`        | bob, carol        |
| `C`        | carol             |
| `D`        | dave              |

**GitLab** — members come from `GET /groups/:path/members/all`, which includes
the group's direct members, members **inherited from ancestor (parent) groups**,
and members of **invited (shared) groups** — but **not** members who sit only in a
*descendant subgroup*. Naming a *subgroup* captures it plus everything above it;
naming a parent group does **not** reach down into its subgroups.

Group `A`, subgroups `A/B ▸ A/B/C`, separate group `D`, and group `E` invited into
`A/B`; direct members `alice→A`, `bob→A/B`, `carol→A/B/C`, `dave→D`, `erin→E`:

| Group path named | Resolves to             |
|------------------|-------------------------|
| `A`              | alice                   |
| `A/B`            | alice, bob, erin        |
| `A/B/C`          | alice, bob, carol, erin |
| `D`              | dave                    |

In short: on **GitHub** name the team at the *top* of the hierarchy to cover
everything beneath it; on **GitLab** name the *exact subgroup* you mean (it also
covers ancestor and invited-group members). A GitLab *parent-group* path will
**not** match reviewers who live only in its subgroups — the group resolves
successfully but without them, so their approvals won't count toward the owning
team. Name the *exact subgroup* instead.

When membership cannot be resolved at all (missing read scope, or the API call
fails) the bot degrades gracefully rather than failing hard: reviewer filtering
accepts all reviews.

### Validation rules

Checked at startup; any failure aborts boot:

- `provider` is `github` (default) or `gitlab`.
- Repository `name`s are unique (case-insensitive). GitHub names are exactly
  `org/repo`; GitLab names allow nested groups
  (`group/subgroup/project`).
- `github-team-slug` is only valid on GitHub repos; `gitlab-group-path` and a
  per-repo `gitlab:` block are only valid on GitLab repos.
- `exclude-author-teams` is valid on both providers; the list is optional, but
  any entry present must be non-blank. The author-admission gate is active only
  while the list is non-empty.
- `owning-team` must exist in `enums.escalation-teams`; `tags` / `impact` must
  reference `enums.tags` / `enums.impacts`.
- Each repo has **either** an `sla` block **or** a non-empty `paths` list.
- When any repo uses `provider: gitlab`, `gitlab.token` must resolve (globally
  or per-repo) and `gitlab.api-base-url` must include the `/api/v4` segment with
  no trailing slash.
- When any repo uses `provider: github`, the `github` block must be configured
  for the chosen `auth-mode` (token, or all three App fields).
- A `messages.escalated` override is rejected on a no-SLA repo (it can never
  fire).

### Customising the Slack messages

Each repo can override the default Slack copy for any event with a CEL
expression. Templates compile at startup; a bad template logs a warning and
falls back to the built-in default (the feature is fail-safe). The provider only
selects the **default** wording (GitHub says "PR #N", GitLab says "MR !N") — a
custom override always wins.

```yaml
    messages:
      detected:           '"PR " + string(pr_number) + " detected. SLA: " + sla_duration + ", deadline: " + sla_deadline + "."'
      escalated:          '"Contact #pr-reviews in Slack to chase this review."'
      approved:           '"PR " + string(pr_number) + " approved — ready to merge!"'
      changes-requested:  '"Changes requested on PR " + string(pr_number) + ". Please review the feedback."'
      awaiting-merge:     '"PR " + string(pr_number) + " approved by code owners — ready to merge!"'
      merge-escalated:    '"Contact #pr-reviews in Slack to chase this merge."'
      merged:             '"PR " + string(pr_number) + " merged. Thanks!"'
      closed:             '"PR " + string(pr_number) + " closed."'
```

Available CEL variables:

| Variable        | Type   | Notes                                                       |
|-----------------|--------|-------------------------------------------------------------|
| `pr_number`     | int    | Convert with `string(pr_number)` for concatenation          |
| `pr_url`        | string | Full PR/MR URL                                             |
| `repo_name`     | string | `org/repo` (GitHub) or `group/.../project` (GitLab)         |
| `repo_url`      | string | Full repository URL                                        |
| `owning_team`   | string | Team code from `enums.escalation-teams`                     |
| `sla_duration`  | string | e.g. `2 days`; empty for no-SLA repos                       |
| `sla_deadline`  | string | e.g. `Wed 08 May at 17:00 UTC`; empty for no-SLA repos      |
| `provider`      | string | `github` or `gitlab`                                        |

Setting an `escalated` message on a no-SLA repo is rejected at startup.

## Roles

Every authenticated user is assigned one or more roles that control what they can do in the UI.

| Role | Who it's for | Capabilities |
|---|---|---|
| `ROLE_USER` | Everyone — assigned automatically on login | View tickets |
| `ROLE_LEADERSHIP` | Support leads | View tickets, metrics dashboards, and aggregate views |
| `ROLE_SUPPORT_ENGINEER` | Support team members | Everything in `ROLE_LEADERSHIP` plus manage tickets: update status, assign, tag, close |
| `ROLE_ESCALATION` | Teams that *receive* escalations | Resolve escalations raised against their team |

Roles are additive — a user can hold multiple roles simultaneously.

### Assigning roles via Slack groups (recommended)

The simplest way to manage roles is to point `team.support.group-ref` and `team.leadership.group-ref` at Slack user groups. At login time the API resolves group members from Slack and assigns the corresponding role — no redeployment needed when membership changes.

```yaml
team:
  support:
    name: Core Support
    group-ref: slack:<SLACK_GROUP_ID>       # members get ROLE_SUPPORT_ENGINEER
  leadership:
    name: Support Leadership
    group-ref: slack:<SLACK_GROUP_ID>       # members get ROLE_LEADERSHIP

platform-integration:
  enabled: true                             # must be true or the app fails to start
  teams-scraping:
    static:
      enabled: true                         # no teams needed — acts as a no-op placeholder
```

Add or remove people from those Slack groups and their role takes effect at their next login.

> **Prerequisite:** the Slack bot token must have the `usergroups:read` scope. If the scope is missing, group membership resolution fails silently and no support/leadership roles are assigned.

> **Note:** Slack group membership is resolved directly via the Slack API and does not depend on `platform-integration`. However, `platform-integration.enabled: true` is required or the app will fail to start. If you are not using any cloud identity source, the `teams-scraping.static` block with no teams listed is sufficient.

### Assigning roles via LDAP groups (Dex)

When authenticating through Dex with an LDAP backend, roles can alternatively be derived from LDAP group membership via the `platform-integration.jwt-groups` config. Dex populates a `groups` claim in the ID token with the user's LDAP groups; the API maps those to team codes which resolve to roles.

```yaml
platform-integration:
  jwt-groups:
    enabled: true
    claim-name: groups          # LDAP groups claim emitted by Dex
    mappings:
      - group-ref: "jwt:support-admins"
        team-code: support      # Must match team.support.code → ROLE_SUPPORT_ENGINEER
      - group-ref: "jwt:support-leads"
        team-code: support-leadership  # Must match team.leadership.code → ROLE_LEADERSHIP
```

This path requires `platform-integration.jwt-groups.enabled: true` and only applies to the `dex` OAuth provider — Google and Azure logins are not affected.

### `ROLE_ESCALATION`

`ROLE_ESCALATION` is for teams that *receive* escalations — typically product or platform teams outside the core support team.

When a support engineer escalates a ticket, the bot tags the team's Slack group in the thread — no UI login required. Those who do log into the UI get `ROLE_ESCALATION`, which gives them a dedicated view of escalations assigned to their team.

Unlike `ROLE_SUPPORT_ENGINEER` and `ROLE_LEADERSHIP` (resolved from the `team.support` / `team.leadership` Slack groups), `ROLE_ESCALATION` membership comes from `platform-integration.teams-scraping`. That roster can be sourced from a Slack usergroup (`slack:`), Azure, GCP, Kubernetes, or a static map:

```yaml
enums:
  escalation-teams:
    - label: Platform Team
      code: platform-team                   # must match platform-integration.teams-scraping name below
      group-ref: slack:<SLACK_GROUP_ID>     # Slack usergroup tagged on escalation (non-slack refs also need slack-mention-group-id)

platform-integration:
  enabled: true
  teams-scraping:
    static:                                 # or core-platform / k8s-generic / gcp / azure
      enabled: true
      teams:
        - name: platform-team              # must match enums.escalation-teams[].code above
          group-ref: <CLOUD_GROUP_ID>      # cloud group whose members get ROLE_ESCALATION
```

> **Known limitation:** since the Slack group ID is already configured on each escalation team for tagging, using it for membership resolution too (as support/leadership do) would be simpler for Slack-first deployments — but this is not currently supported.
