# OpenCode IDEA Auto Refresh

This repository contains two small local plugins:

- `src/main/...`: an IntelliJ IDEA plugin that exposes `http://127.0.0.1:17891/opencode/reload` and refreshes the matching open project.
- `opencode/plugins/idea-refresh.js`: an OpenCode plugin that notifies IDEA after file edits or when the session becomes idle.

## Build The IDEA Plugin

Install Gradle 8.2+ if it is not already available:

```bash
brew install gradle
```

Build the plugin:

```bash
gradle buildPlugin
```

The installable zip will be generated under:

```text
build/distributions/
```

Install it from IDEA:

```text
Settings -> Plugins -> Gear icon -> Install Plugin from Disk...
```

Restart IDEA after installation.

## Configure OpenCode

Copy or symlink the OpenCode plugin into the global plugin directory:

```bash
mkdir -p ~/.config/opencode/plugins
cp opencode/plugins/idea-refresh.js ~/.config/opencode/plugins/idea-refresh.js
```

Add the plugin path to `~/.config/opencode/opencode.json`:

```json
{
  "plugin": [
    "~/.config/opencode/plugins/idea-refresh.js"
  ]
}
```

## Verify

Start IDEA with your project open, then test the endpoint:

```bash
curl -i "http://127.0.0.1:17891/opencode/reload?root=/absolute/path/to/project"
```

Expected response:

```text
HTTP/1.1 202 Accepted
queued
```

Then start OpenCode in the same project and edit a file. IDEA should refresh within a few hundred milliseconds.

## Configuration

The OpenCode plugin supports environment overrides:

```bash
export OPENCODE_IDEA_REFRESH_ENDPOINT="http://127.0.0.1:17891/opencode/reload"
export OPENCODE_IDEA_REFRESH_DEBOUNCE_MS="300"
```

The IDEA plugin supports a JVM system property for the port:

```text
-Dopencode.idea.refresh.port=17891
```

If you change the IDEA port, also change `OPENCODE_IDEA_REFRESH_ENDPOINT`.

## Behavior

OpenCode side:

- Collects changed files in a short debounce window.
- Sends `{ root, files }` to IDEA.
- Ignores failures silently when IDEA is not running.

IDEA side:

- Listens only on `127.0.0.1`.
- Matches the request to currently open projects.
- Refreshes the project root and changed file parents.
- Debounces frequent requests to avoid excessive VFS refreshes.
