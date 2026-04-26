# AGENTS.md

本文件用于说明 GenX Code 在本仓库中工作时需要遵循的约束。

## 构建与验证

- 项目命令统一使用 Gradle Wrapper，不要依赖单独安装的 `gradle`。
- 构建可安装的 IDEA 插件使用 `./gradlew buildPlugin`。
- 本地手动联调使用 `./gradlew runIde` 启动带插件的沙箱 IDE。
- 当前 `src/test` 下没有测试代码，因此代码改动后的主要验证方式是 `buildPlugin`。

## 架构说明

- 本仓库是双端联动：IDEA 插件位于 `src/main`，OpenCode 侧插件位于 `opencode/plugins/idea-refresh.js`。
- IDEA 插件仅监听 `127.0.0.1`，除非用户明确要求，否则不要改成对外监听。
- 如果通过 `-Dopencode.idea.refresh.port` 修改了 IDEA 插件端口，必须同步更新 `OPENCODE_IDEA_REFRESH_ENDPOINT`。
