const DEFAULT_ENDPOINT = "http://127.0.0.1:17891/opencode/reload"
const DEFAULT_DEBOUNCE_MS = 300
const FILE_CHANGE_EVENTS = new Set([
  "file.edited",
  "file.created",
  "file.deleted",
  "file.watcher.updated",
  "file.watcher.created",
  "file.watcher.deleted",
])

export const IdeaRefreshPlugin = async ({ directory, worktree, client }) => {
  const endpoint = process.env.OPENCODE_IDEA_REFRESH_ENDPOINT || DEFAULT_ENDPOINT
  const debounceMs = Number(process.env.OPENCODE_IDEA_REFRESH_DEBOUNCE_MS || DEFAULT_DEBOUNCE_MS)
  const extensions = parseExtensions(process.env.OPENCODE_IDEA_REFRESH_EXTENSIONS)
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
    if (typeof file !== "string" || file.length === 0) {
      return
    }

    const absolutePath = toAbsolutePath(file)
    if (!matchesExtension(absolutePath)) {
      return
    }

    changedFiles.add(absolutePath)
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

  function matchesExtension(file) {
    if (extensions.length === 0) {
      return true
    }

    const lowerFile = file.toLowerCase()
    return extensions.some((extension) => lowerFile.endsWith(extension))
  }

  await log("info", "OpenCode IDEA refresh plugin initialized", {
    endpoint,
    projectRoot,
    debounceMs,
    extensions,
  })

  return {
    event: async ({ event }) => {
      if (FILE_CHANGE_EVENTS.has(event.type)) {
        schedule(fileFromEvent(event))
      }
    },
  }
}

function parseExtensions(value) {
  if (!value) {
    return []
  }

  return value
    .split(",")
    .map((extension) => extension.trim().toLowerCase())
    .filter(Boolean)
    .map((extension) => extension.startsWith(".") ? extension : `.${extension}`)
}
