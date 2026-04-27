# OpenCode IDEA 自动刷新

这个仓库包含一组本地联动插件，用于在 OpenCode 修改文件后自动通知 IntelliJ IDEA 刷新项目文件。

- `src/main/...`：IntelliJ IDEA 插件，暴露 `http://127.0.0.1:17891/opencode/reload` 接口，并刷新匹配的已打开项目。
- `opencode/plugins/idea-refresh.js`：OpenCode 插件，在文件编辑、新增或删除后通知 IDEA。

## 仓库结构

这是一个双端联动仓库：

- IDEA 侧插件代码位于 `src/main`。
- OpenCode 侧插件代码位于 `opencode/plugins/idea-refresh.js`。

默认情况下，IDEA 侧只监听本机 `127.0.0.1`，不会对外网开放。

## 构建 IDEA 插件

请优先使用仓库自带的 Gradle Wrapper，不要依赖本机单独安装的 `gradle`。

构建可安装插件包：

```bash
./gradlew buildPlugin
```

构建产物位于：

```text
build/distributions/
```

如果要本地手动联调，可启动带插件的沙箱 IDE：

```bash
./gradlew runIde
```

当前仓库没有 `src/test` 测试代码，因此 `./gradlew buildPlugin` 是改动后的主要验证方式。

## 在 IDEA 中安装

在 IntelliJ IDEA 中选择：

```text
Settings -> Plugins -> Gear icon -> Install Plugin from Disk...
```

选择 `build/distributions/` 下生成的 zip 包并安装，随后重启 IDEA。

## 配置 OpenCode

把 OpenCode 插件复制到全局插件目录：

```bash
mkdir -p ~/.config/opencode/plugins
cp opencode/plugins/idea-refresh.js ~/.config/opencode/plugins/idea-refresh.js
```

然后在 `~/.config/opencode/opencode.json` 中注册插件：

```json
{
  "plugin": [
    "~/.config/opencode/plugins/idea-refresh.js"
  ]
}
```

## 验证方式

先确保 IDEA 已打开目标项目，然后测试本地刷新接口：

```bash
curl -i "http://127.0.0.1:17891/opencode/reload?root=/absolute/path/to/project"
```

期望返回：

```text
HTTP/1.1 202 Accepted
queued
```

之后在同一个项目目录中启动 OpenCode，并编辑任意文件。正常情况下，IDEA 会在几百毫秒内刷新对应目录或文件。

## 配置项

OpenCode 侧支持以下环境变量：

```bash
export OPENCODE_IDEA_REFRESH_ENDPOINT="http://127.0.0.1:17891/opencode/reload"
export OPENCODE_IDEA_REFRESH_DEBOUNCE_MS="300"
export OPENCODE_IDEA_REFRESH_EXTENSIONS=".java,.kt"
```

`OPENCODE_IDEA_REFRESH_EXTENSIONS` 为可选配置，使用逗号分隔文件后缀名。未配置时通知所有文件变更；配置后只通知匹配后缀的文件，例如 `.java` 或 `java` 都会匹配 Java 文件。

IDEA 侧支持通过 JVM 参数修改端口：

```text
-Dopencode.idea.refresh.port=17891
```

如果修改了 IDEA 侧端口，必须同步更新 `OPENCODE_IDEA_REFRESH_ENDPOINT`，否则 OpenCode 会继续请求旧端口。

## 行为说明

OpenCode 侧：

- 仅在文件编辑、新增或删除后通知 IDEA。
- 可通过 `OPENCODE_IDEA_REFRESH_EXTENSIONS` 限制触发通知的文件后缀名。
- 在短暂的 debounce 窗口内收集变更文件。
- 向 IDEA 发送 `{ root, files }` 请求体。
- 如果 IDEA 未运行，失败会被静默忽略，只记录 best-effort 日志。

IDEA 侧：

- 仅监听 `127.0.0.1`。
- 根据请求中的项目根路径或文件路径匹配当前已打开项目。
- 刷新项目根目录，以及变更文件及其父目录。
- 对频繁请求做 debounce，避免过度触发 VFS 刷新。
