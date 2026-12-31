---
title: Getting started
parent: External
nav_order: 2
---

# Getting started

The `cs30` tool is a single Java program you run from a terminal to manage your courses.

## What you need

- **Java 21.** Check with `java -version`.
- **The `cs30` jar.** Get it from the project's releases, or build it from source:
  ```bash
  ./gradlew :cli:bootJar
  # produces cli/build/libs/cs30-1.0-SNAPSHOT.jar
  ```
- **Access to the CS30 database.** The tool writes courses, students, and labs into the same database the server uses. Either run the tool on the server (where that connection is already configured) or pass the connection on the command line — see below. The Canvas commands (`course2canvas`, `submissions2canvas`) are the exception: they go through the server over HTTPS and need a server URL and CLI token instead — see the [command reference]({% link external/cli-reference.md %}#canvas).
- **Your problem ZIP files** — only if you're adding problems with `addproblem`. The command uploads the ZIP to the server over HTTP; Docker runs on the server, not on your machine. `addproblems` (batch add) still requires Docker and direct repo access on the machine running the command.

## Running a command

```bash
java -jar cs30-1.0-SNAPSHOT.jar <command> [options]
```

Every command has `--help`:

```bash
java -jar cs30-1.0-SNAPSHOT.jar --help
java -jar cs30-1.0-SNAPSHOT.jar addcourse --help
```

## Connecting to the server

Every command works through the cs30 server over HTTPS, so it runs from your own machine as well as on the server. It needs two things: the server's address and your CLI token (the admin token from the admin dashboard, or your own from the TA dashboard under **CLI Token**). Give them once, and every command uses them:

```bash
java -jar cs30-1.0-SNAPSHOT.jar doctor    # asks for both and writes them to cs30.properties
```

or on each command, or in the environment:

```bash
java -jar cs30-1.0-SNAPSHOT.jar findstudent --email=jane@sjsu.edu \
  --server=https://sjsu.cs30.app --token=<your CLI token>

export CS30_BACKEND_URL='https://sjsu.cs30.app'
export CS30_ADMIN_TOKEN='<your CLI token>'
```

The rest of the docs leave these out so the examples stay readable. Running on the server itself, use the same public https address, so the certificate matches. (Earlier releases connected to the database with `--db-url`, `--db-user` and `--db-pass`; those options are gone.)

## A safe first command

`findstudent` and `findcourse` only read; they change nothing. Use one to confirm your connection works:

```bash
java -jar cs30-1.0-SNAPSHOT.jar findstudent --email=you@sjsu.edu
```

If that prints the student's courses (or says none were found), you're set; an error says what is missing - the address, the token, or a server it cannot reach. Next: [set up a course]({% link external/usage.md %}).

> `java -jar cs30-1.0-SNAPSHOT.jar serve ...` starts the web server instead of running a command. That's for whoever operates the server, not for course setup — you won't use `serve`.
