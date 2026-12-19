<p align="center">
  <img src="docs/vyme-logo.png" alt="Vyme Agent" width="150" />
</p>

<h1 align="center">Vyme Agent</h1>

<p align="center">
  A personal AI agent that runs on Android · Bring your own keys (BYOK)
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-blue.svg" alt="License GPL-3.0" /></a>
  <img src="https://img.shields.io/badge/Platform-Android-green.svg" alt="Android" />
  <a href="https://github.com/Abdull247/VymeAgent/releases"><img src="https://img.shields.io/github/v/release/Abdull247/VymeAgent?display_name=tag&include_prereleases" alt="Latest release" /></a>
</p>

---

## What is Vyme Agent?

Vyme Agent is a personal AI agent that runs on Android. It uses **BYOK (bring your own key)**: you add your own API key, endpoint and model from the provider you choose. No account, no subscription and no bundled model. The agent can chat, use tools, read and write workspace files, run commands in a terminal, and work with a local Linux container or a remote SSH server.

## Capabilities

- **Any model you bring** — supports OpenAI, Anthropic and Gemini compatible APIs, custom providers and multiple keys per provider.
- **Real tools** — read, write and edit files, run shell commands, use a terminal, browse the web, search code and manage tasks.
- **Local container and remote SSH** — run commands in a built-in Alpine Linux container, or connect to a remote server.
- **Projects, editor and Git** — file tree, syntax-highlighted editor, Markdown preview and visual Git operations.
- **Extensible agent** — subagents, skills, MCP servers, memory, reusable prompts and tool permissions.
- **Checkpoints, backup and themes** — roll back file edits, export or import encrypted backups, and customize the appearance.

## Screenshots

<table>
  <tr>
    <td align="center" width="50%">
      <img src="Screenshots/chat-welcome.jpg" alt="New chat screen" width="280" /><br />
      <sub>New chat</sub>
    </td>
    <td align="center" width="50%">
      <img src="Screenshots/sidebar.jpg" alt="Sidebar with projects, tools and chats" width="280" /><br />
      <sub>Sidebar: projects, tools and chats</sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="50%">
      <img src="Screenshots/file-diff.jpg" alt="Agent writes a file and shows the diff" width="280" /><br />
      <sub>File edits with a diff</sub>
    </td>
    <td align="center" width="50%">
      <img src="Screenshots/tool-permission.jpg" alt="Tool permission dialog before a file write" width="280" /><br />
      <sub>Tool permission prompt</sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="50%">
      <img src="Screenshots/settings.jpg" alt="Settings screen" width="280" /><br />
      <sub>Settings</sub>
    </td>
    <td align="center" width="50%">
      <img src="Screenshots/ai-vendors.jpg" alt="AI vendors list" width="280" /><br />
      <sub>Bring your own AI vendor</sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="50%">
      <img src="Screenshots/editor.jpg" alt="Code editor with Markdown file" width="280" /><br />
      <sub>Editor with syntax highlighting</sub>
    </td>
    <td align="center" width="50%">
      <img src="Screenshots/modes-menu.jpg" alt="Attach menu with Build, Plan and Ask modes" width="280" /><br />
      <sub>Build, Plan and Ask modes</sub>
    </td>
  </tr>
</table>

## Requirements

- Android 8.0+ (API 26)
- arm64-v8a device or x86_64 emulator
- An API key from your chosen AI provider

## Build from source

```bash
git clone https://github.com/Abdull247/VymeAgent.git
cd VymeAgent
./gradlew :app:assembleUniversalDebug
```

JDK 17 and the Android SDK are required. Build outputs are written under `app/build/outputs/`.

CI signing setup is described in [.github/workflows/README.md](.github/workflows/README.md).

## Credits

Vyme Agent is a rebranded fork of **[AiCode-Glass](https://github.com/hwsyyds666/Aicode-Glass)** by [hwsyyds666](https://github.com/hwsyyds666), which is itself based on **[AiCode](https://github.com/jieapi/aicode)** by [jieapi](https://github.com/jieapi). All credit for the original project, design and implementation belongs to the original authors.

Third-party components and their licenses are listed in [NOTICE](NOTICE).

## License

Vyme Agent is released under the [GNU General Public License v3.0](LICENSE). You can redistribute it and/or modify it under the same license.
