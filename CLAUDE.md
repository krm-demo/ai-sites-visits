# Notes for Claude Code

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
- AWS account 560574854768, region us-east-1. Read-only commands are fine. Deploying (`scripts/deploy.sh`), registering
  sites (`scripts/add-site.sh`) or any change to IAM, DynamoDB, Lambda, CloudFront, ACM or Route 53: ask the owner first.
- Licence: Apache 2.0. New source files need no header, but `NOTICE` must stay.
- README and other Markdown files describe only what exists now and what could be done next. No accounts of past
  discussions, considered-and-dropped options or "originally we thought" passages.
- Commit messages: short imperative subject.
