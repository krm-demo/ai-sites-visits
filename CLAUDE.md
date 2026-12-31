# Notes for Claude Code

<!-- krm-demo-rules:begin. The same block is in every repository of krm-demo: change it in all of them at once. -->
## Rules for every AI session that commits here

These rules hold for every session: local, cloud or phone, in this repository or in any other repository of
krm-demo. Several sessions often work at the same time, sometimes in one repository. The full version is the
`krm-demo-workshop` skill on claude.ai.

**Tasks**
- Tasks arrive as GitHub issues labelled `claude-code`. A PR references its issue (`Part of #N` or `Closes #N`).
  Tick the checklist of the issue as you go, and comment on the issue when something blocks you.
- Close the issue when everything is merged and CI is green; afterwards look for new `claude-code` issues.

**Branches and pull requests**
- Work on a branch, never directly on the default branch. Commit as `krm-demo <krm-demo@users.noreply.github.com>`.
- Merge only with `gh pr merge <N> --merge --delete-branch`. **Never squash or rebase**: the history stays as it is.
- Never force-push.
- Merge only a green PR: `gh pr checks <N> --watch --fail-fast && gh pr merge <N> --merge --delete-branch`. `main` is
  protected by the ruleset "protect main" (the check `build` must pass, changes only through a PR, merge commits only,
  no force-push); when a rule gets in the way, ask the owner, never get around it.
- No stale pull requests or branches: when the work ends, everything is merged (and released when that is due) or
  deleted. Do not leave a PR "for later".
- Parallel sessions: before you start, run `gh pr list`. Do not touch branches or PRs of another session. When the
  work overlaps, agree in a comment on the other PR who merges first; the second one merges the default branch
  into its own branch with a plain merge.
- Pass long PR and issue texts with `--body-file`, not on the command line.

**Releases and publishing**
- **Ask the owner before anything that publishes**: Maven Central, the Gradle Plugin Portal, krm-demo.org (tags `v*`),
  or a release of this repository that others download. Pushing to the default branch and previews are ordinary work.
- The native binaries of th-tool and their channels (th-tool-native, homebrew-native, scoop-native, linux-native) are
  updated by the GitHub App `krm-demo-release-bot`: do not run or edit their release workflows by hand.

**Safety**
- Never print secrets (tokens, keys, passwords): not in output, logs, commits or PRs.
- Do not publish the owner's email address or send it to external services.
- On the owner's machine, never run `jbang app install` or `jbang app setup`: they append PATH lines to `~/.zshrc`
  and `~/.bash_profile`.
- AWS: read-only commands only; ask the owner before changing IAM, S3, CloudFront, ACM or Route 53.
<!-- krm-demo-rules:end -->

Read `README.md` first: what the service does, the table layout, the API, how sites connect.

- Java 21, Maven, package `org.krmdemo.sitesvisits`. Keep the jar small: AWS SDK v2 `dynamodb` with `url-connection-client` only,
  no frameworks, no JSON library (the runtime reads the input; `Json` writes the answers). Startup work belongs in static
  initializers (SnapStart snapshots it).
- Business logic stays independent of Lambda and DynamoDB (`VisitsApi`, `Visitor`, `SiteRegistry`, `Json`), tested with
  the in-memory store. `mvn -B verify` must pass; CI (`.github/workflows/build.yml`) runs it and `cfn-lint`.
- The API contract is used by other repositories (krm-demo/krm-demo-org-site, facade-service-pro/website): do not change
  paths, parameters or answer fields without updating README "API" and telling the owner.
- Privacy: no IP address, no cookie, no other personal data. The site is taken from the `Origin` header, never from the
  query, for writes.
- AWS account 560574854768, region us-east-1. Read-only commands are fine. A merge to `main` deploys
  (`.github/workflows/build.yml`): merge a change of `infra/` or of what the API answers only when the owner agreed to it. Nothing is
  deployed by hand. `infra/github.yaml` (the rights of the deploy) is changed only by the owner.
- Licence: Apache 2.0. New source files need no header, but `NOTICE` must stay.
- README and other Markdown files describe only what exists now and what could be done next. No accounts of past
  discussions, considered-and-dropped options or "originally we thought" passages.
- Commit messages: short imperative subject.
