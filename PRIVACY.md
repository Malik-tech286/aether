# Privacy Policy for Aether

Last updated: September 6, 2026

Aether runs on your device. It is a tool that connects to services you
choose and configure yourself. I built it so that your data stays between you
and those services. This page explains what the app handles and what it does
with it.

## What the app stores on your device

Everything the app needs to work is stored locally: your chats and agent
history, files you open or edit through the file manager, your settings, and
the credentials you enter. Credentials such as API keys, GitHub tokens, and
sign-in tokens for MCP servers are kept in encrypted storage that uses the
Android Keystore. Chats and files remain local unless you use a feature that sends them to a service as described below.

## What the app sends, and where

When you use the agent, the app sends your prompts and the context needed to answer
them (which can include file contents and command output from your device) to
the AI provider you configured, for example OpenAI, Anthropic, or any other
OpenAI-compatible endpoint you entered. Web search queries go to the search
service you configured, or to public search engines when no API key is set.
If you connect a GitHub account, you create a personal access token on
GitHub and paste it into the app. The app checks the token by calling
GitHub's API with it and saves it only after GitHub confirms it belongs to
you. The token is sent only to GitHub: for the check, for repository
requests, and for Git operations. There is no separate login server between
you and GitHub. If you add an MCP server, the app talks to that server directly, and
any OAuth sign-in happens between you and that server.

Which services receive data, and what keys they use, is entirely up to you.
If you remove or change a provider, server, or key in settings, the app stops
using it.

## What I collect

The app has no analytics, advertising, crash reporting, or telemetry.

## Backups

App data may be included in backups handled by your device's backup system
and your Google account settings. You can turn that off in your device's
backup settings.

## Aether Engineering Lab

The Engineering Lab runs on the project you open, on this device. Its checks read files in the
workspace and do not upload them. Three features use the network, and only when you press their
button:

- **Supply Chain: Check advisories.** Sends package names, versions and ecosystems to `osv.dev`
  (Google's Open Source Vulnerabilities database), in one batch request. No file path, no source
  line, no project name and no secret is included. The request body is built by
  `OsvClient.buildQueryBody`, and a test asserts that no path can reach it.
- **Model Evaluation: Run benchmark.** Sends the benchmark prompts to the model providers you have
  configured, through the same connection and key the chat uses. Their own terms and retention apply
  to those requests, exactly as they do for a normal chat message.
- **Nothing else.** Security scans, test discovery, Gradle runs, git worktree operations, release
  checks and SBOM export all stay on the device.

Reports you export (JSON security report, HTML report, CycloneDX/SPDX SBOM) are written to the app's
cache directory and handed to the system share sheet only when you choose to share them. Credentials
found by the Security Center are masked in every report: the provider prefix and a SHA-256
fingerprint are kept, the secret itself is not.

## Children

The app is a developer and power-user tool and is not directed at children
under 13.

## Changes

If the app's data handling ever changes, I will update this page and the
change will be reflected in the app's store listing.

## Contact

Questions or concerns: open an issue at
https://github.com/Sanuu7/Aether/issues
### Engineering Lab

The lab reads the project the user has open and runs on the device. The one request it can make is
an advisory lookup to osv.dev, which carries package names, versions and ecosystems and nothing else,
and only after the user taps the button. Benchmark runs send the suite's own prompts to the model
providers the user already configured, through the same connection and key the chat uses. The Test
Lab's crash analysis reads pasted logcat text on the device and never uploads it.
