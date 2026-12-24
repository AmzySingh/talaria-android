# Security

## Reporting a problem

Please don't open a public issue. Use **Report a vulnerability** on this repository's **Security** tab, so that only the maintainer sees it. Say which version you use, what happens and how to repeat it. Leave out real keys, addresses and chats.

This is a personal project, so there is no promised response time. Fixes go into the newest release only.

## Before you use Talaria

- **An agent's API key can run commands on that agent's machine.** Anyone who has it can too. Treat it like a password.
- Keep your agent off the public internet. Reach it over a private network such as Tailscale, with HTTPS.
- Read a command before you allow it. An agent can be misled by a web page or a file it has read.

What the app does to protect your keys and chats is in [docs/SPEC.md](docs/SPEC.md), section 9.
