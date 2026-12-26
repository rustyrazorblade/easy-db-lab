---
name: profiles
description: Configure and inspect AWS cluster profiles
---
# Profiles

A profile bundles AWS region, credentials, instance preferences, and local working directory. One active profile per session.

Setup (once):
1. `easy-db-lab profile setup` — interactive prompt: region, AWS credentials source. Writes profile dir under `~/.easy-db-lab/profiles/<name>/`. `profile setup --name <name>` sets up another profile.
2. Configure: profile dir holds install templates, kit scaffolds, custom dashboards. Classpath templates serve as defaults when profile has none.

Inspect:
- `easy-db-lab profile show` — active profile name and where it came from, directory path, AWS region, credentials source.

Choose:
- `easy-db-lab profile use <name>` — bind this directory to a saved profile (its `state.local.json`).
- `easy-db-lab profile use --global <name>` — make a saved profile the default (`~/.easy-db-lab/default-profile`).
- A command picks its profile once, at start, from the first that names one: `$EASY_DB_LAB_PROFILE`, the workspace's `state.local.json` (written by `init` and `profile use`), `default-profile`, then `default`. `profile setup --name <name>` sets up `<name>` whatever those name (an invalid `$EASY_DB_LAB_PROFILE` still stops it).

Notes:
- First run: `profile setup` or most commands prompt to set one up.
- Only one profile per invocation. The REPL keeps the profile it started with; restart it to switch.
- A workspace's profile never changes. If its `state.local.json` is missing or broken, restore it as `{"profile": "<name>"}` with the profile the workspace was set up with.

Related: `provisioning`, `kits`.
