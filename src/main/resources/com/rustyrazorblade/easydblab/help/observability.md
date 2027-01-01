---
name: observability
description: Access metrics, logs, traces, and profiles
---
# Observability

Full stack on control node: Grafana, Mimir (metrics), Loki (logs), Tempo (traces), Pyroscope (profiles). Run from workspace dir after `up`.

Every backend writes to S3 while the cluster runs, under the cluster's tenant: `mimir/<tenant>/`, `loki/`, `tempo/`, `pyroscope/`. Each uploads within minutes. `down` stops the OTel collector, then flushes Loki and Mimir and waits for Tempo's last blocks, all at once, before it removes anything; `down --force` lists what it will not save.

Access:
1. `easy-db-lab status` — prints Grafana URL and the Mimir/Loki/Tempo/Pyroscope endpoints. URLs work from your browser; cluster uses Tailscale VPN or SOCKS tunnel.
2. Grafana: port 3000. Dashboards auto-installed after kit start. Core dashboards exist at startup (system, profiling).
3. Direct backend queries (send `X-Scope-OrgID: <tenant>`): Mimir (port 9009, `/prometheus`), Loki (port 3100), Tempo (port 3200), Pyroscope (port 4040).

CLI access:
- Logs: `easy-db-lab logs query` — this cluster's logs from Loki; `-q '<LogQL>'` sends a raw query.
  A line that reaches Loki more than about 90 minutes after its timestamp (a long Loki outage, a node clock far behind) can take up to about 5 minutes to appear; Loki answers lines that old only once their chunk is written to S3.
- Traces: `easy-db-lab tracing search` — this cluster's traces from Tempo; see `help tracing`.
- Profiles: `easy-db-lab profiling services` — which services sent profiles to Pyroscope; see `help profiling`.
- Annotations: `easy-db-lab grafana annotate`, `easy-db-lab grafana backup`.

Dashboards:
- `easy-db-lab grafana update-config` — redeploy all core dashboards.
- Kit dashboards: auto-installed from `dashboards/*.json` in kit resource dir after `start`.

Related: `provisioning`, `kits`.
