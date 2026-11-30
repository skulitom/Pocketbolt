# Adding an agent CLI

Everything above `engine/Engine.kt` is agent-neutral. An agent is one `EngineSpec`
(how to install it, sign in, and what it can be configured to) plus one `Engine`
(its wire protocol, translated to `EngineEvent`s). Add both, then list the spec in
`Engines.all`. Nothing else in the app should need to change; if it does, the
interface is wrong and should be fixed rather than worked around.

## What an agent gets for free

| Need | How |
| --- | --- |
| A Linux userland | `guest.linux(argv, cwd, env)` with `Proc.start` |
| Run buttons, with output for both sides | the `pocketbolt` MCP server over stdio: `/pocketbolt/bin/pocketbolt-bridge mcp`, with `POCKETBOLT_SESSION` in its environment |
| Run buttons without MCP | fenced `bash` / `android` blocks in its text |
| Command logs without MCP | files: `/pocketbolt/runs/<id>/run.json` and `output.log` |
| Opening the sign-in page | `$BROWSER` is `/pocketbolt/bin/open-url` |
| Phone features | the `phone` command |
| Android's own shell | the `android` command |
| Knowing where it is | `LaunchOptions.briefing`, plain Markdown |

Stdio MCP and plain files were chosen because every CLI supports both. Set the
agent's MCP tool timeout high: `suggest_command` waits for a person.

If the CLI can say what is left of its plan, implement `EngineSpec.limits` (asks a process of its
own) and, where a running one can be asked, `Engine.askLimits`. The rest (screens, widget,
warnings) follows. Without them the agent simply shows no usage.

## Claude Code (done, `engine/Claude.kt`)

`claude -p --input-format stream-json --output-format stream-json`, both directions
on pipes. Permission prompts arrive as `control_request` / `can_use_tool`, but only
with `--permission-prompt-tool stdio`; with `--permission-prompts host` alone they
are denied without being asked (checked on 2.1.332).

Usage: the control request `get_usage` with `skip_behaviors` (no scan of transcripts), and
`detached` in a chat, so that nothing waits for it. Marked experimental by its makers. Percentages
there, but shares in `rate_limit_event`, which comes along with answers.

## Codex (done, `engine/Codex.kt`)

- `codex app-server`, JSON-RPC 2.0 over stdio without the `jsonrpc` field. Types come
  from `codex app-server generate-ts` of the installed version (0.172.0), not memory.
- Its own sandbox needs user namespaces or Landlock, which Android does not offer to
  apps, so it runs with `danger-full-access` and approvals are the only gate. The
  policy stays `untrusted` in both modes; the mode picks who answers
  (`approvalsReviewer`: `auto_review` in Auto, `user` in Ask first).
- Two sign-ins: the browser one, whose page has to reach a server on the phone's own
  localhost, and `codex login --device-auth`, which only needs a code typed into a
  page. The second is the one that survives switching apps.
- Usage: `account/rateLimits/read` (all requests may be written at once, before the first answer),
  and `account/rateLimits/updated`, which mentions only what changed.
- A static musl arm64 binary; the release also carries `rg` and `zsh`.

## Antigravity CLI (done, `engine/Acp.kt`; it replaced Gemini CLI)

- `agy acp`, the Agent Client Protocol v1, JSON-RPC over stdio. `AcpEngine` is written
  against the protocol, so another ACP agent should need only a spec.
- The briefing goes in `session/new` as `_meta.antigravity.systemPrompt.append`.
- Modes are `default`, `accept-edits`, `auto`, `plan`. Even in `auto` it asks before
  an MCP tool call, so Pocketbolt's own three tools are answered without asking. They are
  matched on the exact tool name; the title is free text and proves nothing.
- `AGY_CLI_DISABLE_AUTO_UPDATE=1`, and `AGY_CLI_FORCE_FILE_TOKEN_STORAGE=1` because
  the guest has no keyring. Sign out with the ACP `logout` request.
- A prompt sent while a turn runs steers it, so messages are not held back. Its own log
  is `~/.gemini/antigravity-cli/log/acp-*.log`.
- Usage: `agy -p /usage --output-format json`, answered without a model and without a conversation.
  ACP has no request for it. With its input left open it waits; with it closed it answers in seconds.
- Reported elsewhere to crash on phones with a 39-bit address space. 1.5.20 runs
  unpatched on one (POCO C65) under proot.

## Checklist

1. Prove the binary runs from the Commands screen before writing any Kotlin. An
   `adb shell` or `run-as` proof does not count: neither has the app's seccomp filter.
2. Record real protocol lines and unit-test the parser on them (see `LogicTest.kt`).
3. Test: stop mid-turn, deny a permission, kill the process, resume after a restart,
   run a suggested command and have the agent quote its output.
4. Check that its auto-updater is off. Updates go through the Update button.
5. Check its licence. Pocketbolt downloads each CLI from its vendor and redistributes none.
