const DEFAULT_ENDPOINT = "http://127.0.0.1:17891/opencode/reload"
const DEFAULT_DEBOUNCE_MS = 300

export const IdeaRefreshPlugin = async ({ directory, worktree, client }) => {
  const endpoint = process.env.OPENCODE_IDEA_REFRESH_ENDPOINT || DEFAULT_ENDPOINT
  const debounceMs = Number(process.env.OPENCODE_IDEA_REFRESH_DEBOUNCE_MS || DEFAULT_DEBOUNCE_MS)
  const projectRoot = typeof worktree === "string" ? worktree : directory
  const changedFiles = new Set()
  let timer

  async function log(level, message, extra = {}) {
    try {
      await client?.app?.log?.({
        body: {
          service: "opencode-idea-refresh",
          level,
          message,
          extra,
        },
      })
    } catch {
      // Logging is best-effort only.
    }
  }

  async function notifyIdea() {
    const files = Array.from(changedFiles)
    changedFiles.clear()

    try {
      const response = await fetch(endpoint, {
        method: "POST",
        headers: {
          "content-type": "application/json",
        },
        body: JSON.stringify({
          root: projectRoot,
          files,
        }),
      })

      if (!response.ok && response.status !== 202) {
        await log("warn", "IDEA refresh endpoint returned a non-success status", {
          endpoint,
          status: response.status,
        })
      }
    } catch (error) {
      await log("debug", "IDEA refresh endpoint is unavailable", {
        endpoint,
        error: String(error?.message || error),
      })
    }
  }

  function schedule(file) {
    if (typeof file === "string" && file.length > 0) {
      changedFiles.add(toAbsolutePath(file))
    }

    clearTimeout(timer)
    timer = setTimeout(notifyIdea, debounceMs)
  }

  function fileFromEvent(event) {
    return event?.properties?.file
      || event?.properties?.path
      || event?.file
      || event?.path
  }

  function toAbsolutePath(file) {
    if (file.startsWith("/") || /^[a-zA-Z]:[\\/]/.test(file)) {
      return file
    }
    return `${projectRoot.replace(/\/$/, "")}/${file.replace(/^\.\//, "")}`
  }

  await log("info", "OpenCode IDEA refresh plugin initialized", {
    endpoint,
    projectRoot,
    debounceMs,
  })

  return {
    event: async ({ event }) => {
      if (event.type === "file.edited" || event.type === "file.watcher.updated") {
        schedule(fileFromEvent(event))
      }

      if (event.type === "session.idle") {
        schedule()
      }
    },
  }
}
