# RAISE Science — PyCharm / JetBrains plugin

A port of the RAISE Science VS Code extension to the IntelliJ Platform, targeting
**PyCharm Community 2024.1**. It reproduces the same left-sidebar UI and the same
functionality: Keycloak login, dataset selection, RAISE project creation, code
upload, and running experiments both on the RAISE infrastructure and locally.

## How it works

The original VS Code webview (`webview.html`) is reused almost verbatim and rendered
inside a JCEF (embedded Chromium) browser in a PyCharm tool window. A small JavaScript
shim provides `acquireVsCodeApi()`, and messages are bridged to Kotlin through a
`JBCefJSQuery`, so the UI behaviour matches the VS Code version. The TypeScript logic
was reimplemented in Kotlin against the same backend endpoints.

### Mapping to the VS Code extension

| VS Code (TypeScript)            | PyCharm (Kotlin)                              |
|---------------------------------|-----------------------------------------------|
| `extension.ts` CustomViewProvider | `RaisePanel.kt` + `RaiseToolWindowFactory.kt` |
| `webview.html`                  | `resources/webview/webview.html` (+ bridge shim) |
| `authUtils.ts`                  | `AuthService.kt` (tokens in PasswordSafe)     |
| `uploadScript.ts`               | `UploadScript.kt`                             |
| `runExperiment.ts`              | `RunExperiment.kt`                            |
| `project.ts`                    | `Projects.kt`                                 |
| `datasets.ts`                   | `Datasets.kt`                                 |
| `configFile.ts`                 | `ConfigFile.kt` (`.idea/raise-science.json` + `.env`) |
| `codeEditorChecks.ts`           | `editor/SlashAnnotator.kt`                    |
| `codeQuality.ts`                | `CodeMaintainability.kt` + `editor/MaintainabilityAnnotator.kt` |
| `vscode.window.show*Message`    | `util/Notifier.kt` (IDE notifications)        |
| axios                           | `net/Http.kt` (JDK HttpClient)                |

## Requirements

- **JDK 17** (the IntelliJ Platform 2024.1 build requires it).
- Internet access on first build (Gradle downloads the PyCharm SDK).
- For **Run Locally**: `python` (and `pip`) on your `PATH`; Docker if you use the
  `raise_sdk` simulation option.

## Run it locally (recommended: IntelliJ IDEA)

This is the easiest way to test the plugin.

1. Install **IntelliJ IDEA** (Community Edition is fine) with JDK 17.
2. `File ▸ Open…` and select this `raise-pycharm-plugin` folder. IDEA imports the
   Gradle project automatically.
3. Open the **Gradle** tool window (right edge) ▸ `Tasks ▸ intellij ▸ runIde` and
   double-click it.
4. A sandboxed **PyCharm Community** instance launches with the plugin installed.
   Open any Python project there and you'll see the **RAISE Science** tool window
   on the left.

## Run it from the command line

The wrapper JAR is not committed, so generate it once (needs a local Gradle ≥ 8.5),
then use the wrapper:

```bash
cd raise-pycharm-plugin
gradle wrapper            # one-time: creates gradlew / gradlew.bat
./gradlew runIde          # Windows: gradlew.bat runIde
```

`runIde` downloads PyCharm Community 2024.1 and starts it with the plugin loaded.

## Build an installable package

```bash
./gradlew buildPlugin
```

The result is `build/distributions/raise-science-pycharm-0.0.1.zip`. Install it in any
PyCharm via `Settings ▸ Plugins ▸ ⚙ ▸ Install Plugin from Disk…` and restart.

## Configuration notes

- Backend endpoints and Keycloak settings live in `RaiseConstants.kt`. It currently
  points at the **develop** environment; uncomment the production block to switch.
- The OAuth client id is reused from the VS Code plugin (`raise-vs-plugin`) with the
  same `http://localhost:3030/auth/callback` redirect. If you register a dedicated
  JetBrains client in Keycloak, change `CLIENT_ID` in `RaiseConstants.kt`.
- Tokens are stored with the IDE's **PasswordSafe**, the JetBrains equivalent of the
  VS Code SecretStorage API.
- Output of local runs appears in a **Run** tool window console.
