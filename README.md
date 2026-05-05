# Starlite Plugin

This plugin targets CLion workflows used in Starlite projects. It adds shader tooling, C++ macro-aware highlighting, serialized data references, and debugger auto-attach helpers.

## Feature Summary

### 1. Shader tooling (`.shader` and `.sh`)

- TextMate bundle for sShader and Starlite GLSL syntax highlighting.
- File type override that treats `.sh` files as shader include files in this plugin context.
- Shader symbol navigation via PSI references with include-aware target resolution.
  - Resolves across current file and `#include` graph.
  - Searches project/local includes and Starlite RemoteSDK shader compiler include roots.
- Built-in GLSL function highlighting for common math/texture/barrier intrinsics.
- Formatting support:
  - `Format SShader File` action in `Tools`, editor context menu, and project view context menu.
  - IDE reformat integration through external formatter for `.shader` and `.sh`.
  - Section-aware formatting:
    - Stage sections: `Vertex`, `Fragment`, `Geometry`, `Compute`, `Varying` (and aliases)
    - JSON-like sections: `Property`, `Pass`
  - Stage formatting uses `clang-format` (PATH or bundled CLion binary lookup).

### 2. C++ macro-aware highlighting (CLion Objective-C PSI)

- `SPROPERTY` member highlighting for declarations and resolved usages.
- `SFUNCTION` highlighting for declarations and resolved usages.
- Optional paired source/header lookup (`.cc` + `.h`) while collecting targets.
- Configurable highlight colors in **Settings > Tools > Starlite Plugin**:
  - `SPROPERTY` member color
  - `SFUNCTION` color
  - Hex input + color picker + live preview
  - Persisted in `starlite-plugin.xml`

### 3. Starlite color keyword annotation

- Highlights recognized `Color::...` constants in C++ files (`.h/.hpp/.hh/.hxx/.cc/.cpp/.cxx`).

### 4. Serialized asset reference search for `SPROPERTY` members

- Extends `Find Usages`/reference search so `SPROPERTY` members can resolve references from serialized assets.
- Uses sibling header metadata (`.h.sm`) to extract class GUID.
- Scans serialization files (`.prefab`, `.data`) under `Assets`.
- Parses JSON structures and matches:
  - `script.guid == <classGuid>`
  - member entries under `user` objects

### 5. Debugger attach workflows for build artifacts

- Adds two run configuration types for processes under:
  - `.Artifacts/Build/cc_bin`
- **Starlite Auto Attach**:
  - Attaches to matching running process when available.
  - If no process is running, starts CLion unstarted-process attach watcher.
  - Falls back to polling/waiting for process startup.
  - Rearms auto-attach after debug session stop.
- **Starlite Attach Running**:
  - Attaches only to already running matching processes.
- Startup activity auto-creates both run configurations when artifact directory exists.
- Custom runner supports Run/Debug executors and saves open files before execute.

### 6. Miscellaneous UI

- Tool window (`MyToolWindow`) with a simple random-number shuffle panel.
