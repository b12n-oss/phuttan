# Contributing

This page covers how to build and test phuttan, and the habits that keep a change easy to review.

## Setup

You need a Jolt built from jolt-lang/jolt main at `379575462` or later, which CI builds too (`JOLT_SHA` in `.github/workflows/test.yml`), libmariadb (see [Getting started](getting-started.md)), and docker for the database tests. Clone the repo and run `jolt tasks` to see every command. `jolt info` prints the same list in a shorter form.

## Unit tests

```sh
jolt test                       # every *_test.clj except the *_db_test.clj ones, no database
jolt test phuttan.spec-test     # only the namespaces you name
```

These cover the spec parser, the tokenizer, the read-only check, the type decoder and the library loader, none of which needs a server. They end with a line like `SUMMARY: 43 tests, 339 assertions, 0 failures, 0 errors` and exit non-zero on a failure.

## Database tests

```sh
jolt test:db
```

This starts MySQL 8 and MariaDB 11 in docker, runs the `*_db_test.clj` tests against both, and removes the containers. Docker picks the host ports (`-p 127.0.0.1::3306`), so nothing binds a fixed port and two runs can't collide with a database you already have. The ports, the root password and the CA files the TLS tests use are written to `target/test-db.edn`, and the tests read that file through `PHUTTAN_TEST_DB`.

To keep the containers up between runs, or to point a REPL at them:

```sh
PHUTTAN_KEEP_DB=1 jolt test:db    # leaves both running after the run
jolt db:up                        # start them without running tests
jolt db:down                      # remove both containers and the files under target/
```

`jolt example:users-store` starts the same containers for the [users-store example](https://github.com/b12n-oss/phuttan/tree/main/examples/users-store), which keeps its tests and its own `deps.edn` in its directory. Run it when a change might affect how next.jdbc or HoneySQL code behaves against MySQL.

The containers are `phuttan-test-mysql` and `phuttan-test-mariadb`. After `jolt db:down`, `docker ps -a --filter name=phuttan-test` should list nothing. The first start pulls the images and waits for both servers to answer, which takes a minute or so. If a start fails partway, `up` removes what it started before it rethrows.

To run one db namespace against the running containers:

```sh
PHUTTAN_TEST_DB=target/test-db.edn jolt -A:test -m phuttan.test-runner --db phuttan.jdbc-db-test
```

Never point a test at a real database. Development and write tests go to the throwaway containers.

`.github/workflows/test.yml` runs `jolt test`, `jolt test:db` and `jolt example:users-store` on every push to `main` and every pull request, on Ubuntu with Ubuntu's own `libmariadb3`. That build has different TLS defaults from Homebrew's, so a pass on a Mac doesn't always mean a pass in CI.

## Code metrics

```sh
jolt metrics         # a Markdown report on stdout
jolt metrics:edn     # findings as EDN
jolt metrics:json    # a lean JSON report, for tools
jolt metrics:html    # one HTML page, target/metrics.html unless you name a file
```

These run [jolt-metrics](https://github.com/jlt-commons/jolt-metrics) over the repo. They only report: findings never fail the task, and the exit code is non-zero only for bad usage or a missing directory. Extra arguments go to the tool: an output file (its extension picks the format), `--top N`, `--no-git` and `--exclude GLOB`. Look at the duplicate and complexity findings before you add a function that resembles an existing one.

## The docs site

```sh
jolt site:build     # build docs/guide into _site/
jolt site:serve     # build and serve under /phuttan/, on port 3000 or the one you give
jolt site:clean     # delete _site/
```

The site is built by [jlt-commons/docs-engine](https://github.com/jlt-commons/docs-engine) from `docs/guide/*.md` and `docs/site.edn`. The tasks look for the engine at `$JLT_DOCS_ENGINE`, then `~/dev/jlt-commons/docs-engine`, then a sibling `../docs-engine`, and tell you how to clone it if none is there. Everything is served under the `/phuttan/` base path, so open `http://localhost:3000/phuttan/`. `_site/` is generated and gitignored. `.github/workflows/site.yml` builds and checks the site on every pull request, and on a push to `main` it also deploys it to [b12n-oss.github.io/phuttan](https://b12n-oss.github.io/phuttan/). The deploy only runs while the `PUBLISH_SITE` repository variable is `true`, so setting it to anything else stops publishing without touching the workflow.

Guide pages have no frontmatter. Put links between pages as relative `.md` links, such as `[TLS](tls.md)`, and a ```` ```mermaid ```` fence renders as a diagram.

## Working on the driver registry

jolt-lang/db is pinned to a release by tag and sha in `deps.edn`. To change the registry and phuttan together, point the dependency at a local checkout of jolt-lang/db. Add an alias to your copy of `deps.edn`, and don't commit it:

```clojure
:aliases {:local-db {:override-deps {io.github.jolt-lang/db {:local/root "/path/to/your/db"}}}
          ...}
```

Then run anything with the alias in front of the others:

```sh
jolt -A:local-db:test -m phuttan.test-runner
```

The `jolt test` and `jolt test:db` tasks don't take the alias, so use the command above or edit the dependency itself in your local `deps.edn` while you work. Once your registry change is in a jolt-lang/db release, move the pin to that release's tag and sha.

## Conventions

- Nothing prints a password, a connection URI or a spec map. Error messages name the host and never the credentials, and the unknown-parameter error doesn't echo what you sent. Keep it that way in new code and new tests.
- Everything against a real database stays SELECT-only and needs the owner's say-so. Writes go to the docker containers.
- A gap found in Jolt or jolt-lang/db is filed as an issue on burinc/jolt first. Nothing goes to `jolt-lang/*` before the maintainer agrees.
- `deps.edn` is read by Jolt's reader: no `#"regex"`, `@deref` or `#(...)`. Use `re-pattern`, `deref` and `fn`. Run `jolt tasks` after editing it.
- Code in `src/` is Clojure for Jolt. Don't add a JVM-only dependency.
- Docs: write in a plain, direct voice, with no em-dashes. Keep the README, CHANGELOG and this guide in step with the code in the same commit.

## Pull requests

1. Branch from `main`. One change per branch.
2. Add or change tests with the code. A behaviour that needs a server goes in a `*_db_test.clj`, and one that doesn't goes in a unit test.
3. Run `jolt test`, and `jolt test:db` when you touched anything that talks to the server. Both should end with `0 failures, 0 errors`.
4. Update the README and this guide when behaviour changes, and add a line under Unreleased in `CHANGELOG.md`.
5. Run `jolt site:build` if you edited a guide page, and check that it builds.
6. Open a pull request against `main` that says what changed and why, and paste the test summary lines.

Commits use the repo-local noreply identity. Stage files by name, so a stray file from a test run doesn't slip into a commit.
