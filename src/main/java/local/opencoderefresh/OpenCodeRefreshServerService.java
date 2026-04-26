package local.opencoderefresh;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class OpenCodeRefreshServerService implements Disposable {
    private static final Logger LOG = Logger.getInstance(OpenCodeRefreshServerService.class);
    private static final int DEFAULT_PORT = 17891;
    private static final long REFRESH_DEBOUNCE_MS = 200L;
    private static final Pattern ROOT_PATTERN = Pattern.compile("\"root\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");
    private static final Pattern FILES_PATTERN = Pattern.compile("\"files\"\\s*:\\s*\\[(.*?)]", Pattern.DOTALL);
    private static final Pattern JSON_STRING_PATTERN = Pattern.compile("\"((?:\\\\.|[^\"\\\\])*)\"");

    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "OpenCode Auto Refresh");
        thread.setDaemon(true);
        return thread;
    });
    private final Object pendingLock = new Object();
    private final Map<String, Set<String>> pendingRefreshes = new LinkedHashMap<>();
    private ScheduledFuture<?> pendingTask;
    private HttpServer server;

    public OpenCodeRefreshServerService() {
        startServer();
    }

    private void startServer() {
        int port = Integer.getInteger("opencode.idea.refresh.port", DEFAULT_PORT);
        try {
            InetSocketAddress address = new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port);
            server = HttpServer.create(address, 0);
            server.createContext("/opencode/reload", this::handleReload);
            server.setExecutor(executor);
            server.start();
            LOG.info("OpenCode Auto Refresh listening on http://127.0.0.1:" + port + "/opencode/reload");
        } catch (IOException e) {
            LOG.warn("OpenCode Auto Refresh could not bind localhost refresh endpoint", e);
        }
    }

    private void handleReload(@NotNull HttpExchange exchange) throws IOException {
        try {
            if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
                writeResponse(exchange, 204, "");
                return;
            }

            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod()) && !"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                writeResponse(exchange, 405, "method not allowed\n");
                return;
            }

            RefreshRequest request = readRequest(exchange);
            if (request.root().isBlank() && request.files().isEmpty()) {
                writeResponse(exchange, 400, "missing root or files\n");
                return;
            }

            queueRefresh(request.root(), request.files());
            writeResponse(exchange, 202, "queued\n");
        } catch (RuntimeException e) {
            LOG.warn("OpenCode Auto Refresh failed to handle request", e);
            writeResponse(exchange, 500, "internal error\n");
        }
    }

    private RefreshRequest readRequest(@NotNull HttpExchange exchange) throws IOException {
        if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
            String root = normalizePath(query.getOrDefault("root", ""));
            String file = normalizePath(query.getOrDefault("file", ""));
            List<String> files = file.isBlank() ? List.of() : List.of(file);
            return new RefreshRequest(root, files);
        }

        String body = readBody(exchange.getRequestBody());
        String root = normalizePath(firstJsonString(ROOT_PATTERN, body));
        List<String> files = parseFiles(body);
        return new RefreshRequest(root, files);
    }

    private void queueRefresh(@NotNull String root, @NotNull List<String> files) {
        synchronized (pendingLock) {
            String key = root.isBlank() ? inferRootFromFiles(files) : root;
            Set<String> pendingFiles = pendingRefreshes.computeIfAbsent(key, ignored -> new LinkedHashSet<>());
            pendingFiles.addAll(files);

            if (pendingTask != null) {
                pendingTask.cancel(false);
            }
            pendingTask = executor.schedule(this::flushRefreshes, REFRESH_DEBOUNCE_MS, TimeUnit.MILLISECONDS);
        }
    }

    private void flushRefreshes() {
        Map<String, Set<String>> snapshot;
        synchronized (pendingLock) {
            snapshot = new LinkedHashMap<>(pendingRefreshes);
            pendingRefreshes.clear();
            pendingTask = null;
        }

        ApplicationManager.getApplication().invokeLater(() -> {
            for (Map.Entry<String, Set<String>> entry : snapshot.entrySet()) {
                refresh(entry.getKey(), entry.getValue());
            }
        });
    }

    private void refresh(@NotNull String requestedRoot, @NotNull Set<String> files) {
        Project project = findProject(requestedRoot, files);
        if (project == null) {
            LOG.info("OpenCode Auto Refresh did not find an open project for root=" + requestedRoot + ", files=" + files);
            return;
        }

        LocalFileSystem localFileSystem = LocalFileSystem.getInstance();
        Set<VirtualFile> targets = new LinkedHashSet<>();

        String basePath = project.getBasePath();
        if (basePath != null) {
            VirtualFile projectRoot = localFileSystem.refreshAndFindFileByIoFile(new File(basePath));
            if (projectRoot != null) {
                targets.add(projectRoot);
            }
        }

        for (String filePath : files) {
            if (filePath.isBlank()) {
                continue;
            }

            File ioFile = new File(filePath);
            VirtualFile virtualFile = localFileSystem.refreshAndFindFileByIoFile(ioFile);
            if (virtualFile != null) {
                targets.add(virtualFile);
            }

            File parent = ioFile.getParentFile();
            if (parent != null) {
                VirtualFile virtualParent = localFileSystem.refreshAndFindFileByIoFile(parent);
                if (virtualParent != null) {
                    targets.add(virtualParent);
                }
            }
        }

        if (!targets.isEmpty()) {
            VfsUtil.markDirtyAndRefresh(true, true, true, targets.toArray(VirtualFile[]::new));
        }
    }

    private Project findProject(@NotNull String requestedRoot, @NotNull Set<String> files) {
        Project[] projects = ProjectManager.getInstance().getOpenProjects();
        for (Project project : projects) {
            String basePath = project.getBasePath();
            if (basePath != null && isSameOrNestedPath(basePath, requestedRoot)) {
                return project;
            }
        }

        for (String file : files) {
            for (Project project : projects) {
                String basePath = project.getBasePath();
                if (basePath != null && isSameOrNestedPath(basePath, file)) {
                    return project;
                }
            }
        }

        return null;
    }

    private boolean isSameOrNestedPath(@NotNull String basePath, @NotNull String candidatePath) {
        String base = normalizePath(basePath);
        String candidate = normalizePath(candidatePath);
        if (base.isBlank() || candidate.isBlank()) {
            return false;
        }

        return candidate.equals(base)
                || candidate.startsWith(base + File.separator)
                || base.startsWith(candidate + File.separator);
    }

    private String inferRootFromFiles(@NotNull List<String> files) {
        if (files.isEmpty()) {
            return "";
        }
        File parent = new File(files.get(0)).getParentFile();
        return parent == null ? "" : normalizePath(parent.getPath());
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return Collections.emptyMap();
        }

        Map<String, String> result = new LinkedHashMap<>();
        for (String part : rawQuery.split("&")) {
            String[] pieces = part.split("=", 2);
            String key = decode(pieces[0]);
            String value = pieces.length > 1 ? decode(pieces[1]) : "";
            result.put(key, value);
        }
        return result;
    }

    private static List<String> parseFiles(@NotNull String body) {
        Matcher arrayMatcher = FILES_PATTERN.matcher(body);
        if (!arrayMatcher.find()) {
            return List.of();
        }

        List<String> files = new ArrayList<>();
        Matcher stringMatcher = JSON_STRING_PATTERN.matcher(arrayMatcher.group(1));
        while (stringMatcher.find()) {
            String path = normalizePath(unescapeJsonString(stringMatcher.group(1)));
            if (!path.isBlank()) {
                files.add(path);
            }
        }
        return files;
    }

    private static String firstJsonString(@NotNull Pattern pattern, @NotNull String body) {
        Matcher matcher = pattern.matcher(body);
        return matcher.find() ? unescapeJsonString(matcher.group(1)) : "";
    }

    private static String readBody(@NotNull InputStream inputStream) throws IOException {
        return new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
    }

    private static String decode(@NotNull String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private static String normalizePath(String path) {
        if (path == null || path.isBlank()) {
            return "";
        }
        return new File(path).toPath().normalize().toString();
    }

    private static String unescapeJsonString(@NotNull String value) {
        return value
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
                .replace("\\/", "/")
                .replace("\\n", "\n")
                .replace("\\r", "\r")
                .replace("\\t", "\t");
    }

    private static void writeResponse(@NotNull HttpExchange exchange, int status, @NotNull String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("content-type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream outputStream = exchange.getResponseBody()) {
            outputStream.write(bytes);
        }
    }

    @Override
    public void dispose() {
        if (server != null) {
            server.stop(0);
        }
        executor.shutdownNow();
    }

    private record RefreshRequest(@NotNull String root, @NotNull List<String> files) {
    }
}
