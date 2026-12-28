# mvn-truce

Maven builds that wait for free memory instead of fighting over it.

Several builds at the same time, from terminals, worktrees or coding agents, can take more memory than the computer has. `mvn-truce` is a Maven core extension that lets them run together while they fit, and queues the ones that do not. It needs no server and sends nothing anywhere.

> Early version. Nothing is released yet.

## How it works

1. After Maven has read the projects, and before any goal runs, the build writes a small file, its ticket, in `~/.m2/mvn-truce`. All builds of the user meet there, in any project or worktree.
2. The build asks for the memory that recent builds of the same kind used. A new kind of build asks for the largest amount seen in the project, or 2 GB.
3. It starts when that amount is free. Free is what the system reports as available, less a reserve for everything else, less what the running builds are still expected to take.
4. While it runs, its memory and the memory of every process it started are sampled once per second. The peak is remembered for the next time.

Other programs count too, because the decision uses the memory of the whole computer.

- Small builds can pass a large one that does not fit yet, for two minutes at most.
- Builds started by a person go before the ones of agents.
- A build that was killed gives its place back at once.
- Maven started by another build, for example in a test, does not wait for it.
- A build that needs more than the computer has starts when no other is running.

## Coding agents

An agent sees a silent terminal and may decide that the build is stuck, stop it, and start another one. `mvn-truce` detects Claude Code, Codex, Copilot CLI, Cursor, Gemini CLI, Kilo and OpenCode from their environment variables, and tells them what they cannot see.

While waiting, even with `--quiet`, and again every minute:

```
[mvn-truce] Waiting for memory: this build is expected to use 3.4 GB and 1.2 GB is free for it. Running now: shop (codex). It is queued, not stuck, and no goal has run yet. It starts on its own when there is room, or anyway after 10 min. Stopping it loses its place, and a second build would only wait behind it. A tool with a shorter time limit needs to run it in the background.
```

At the end:

```
[mvn-truce] Peak memory 3.4 GB, highest during shop-core surefire:test, after waiting 48 s to start.
```

When Maven reports that a process was killed, or that a JVM ran out of memory, one more line says which of the two it was. They look alike and need opposite remedies: a JVM at its own limit does not get better with more free memory on the computer. Tests that fail with an `OutOfMemoryError` are only in the test reports, so this line does not see them.

The messages state facts and give no orders. To tell agents about it before their first build, add this to `AGENTS.md` or `CLAUDE.md`:

```markdown
Maven builds on this computer go through mvn-truce, which queues them when memory is short.
There is no need for a lock file or for checking free memory before a build.
A build that prints "[mvn-truce] Waiting" is queued and starts on its own.
`java -jar mvn-truce.jar` shows the queue without starting a build.
```

## Install

It needs Java 17 or later and Linux. On other systems it does nothing.

Build it with `mvn install`, then add it to `~/.m2/extensions.xml` for all projects (Maven 3.10 or later), or to `.mvn/extensions.xml` of one project (also Maven 3.9):

```xml
<extensions>
  <extension>
    <groupId>dev.omatheusmesmo</groupId>
    <artifactId>mvn-truce</artifactId>
    <version>0.1.0-SNAPSHOT</version>
  </extension>
</extensions>
```

## Settings

The first place that has a valid value wins: the command line (`-Dtruce.reserve=4G`), the environment (`MVN_TRUCE_RESERVE=4G`), `.mvn/truce.properties` of the project, `~/.m2/mvn-truce/truce.properties`.

| Setting | Default | |
| --- | --- | --- |
| `truce.mode` | `auto` | `on`, `off`, or `auto`: on unless the `CI` variable is set |
| `truce.reserve` | a tenth of the memory, at least 1 GB | Memory to leave for everything else, such as `4G` or `800M` |
| `truce.default-estimate` | `2G` | What to ask for when nothing is known about the project |
| `truce.max-wait` | `PT10M` | How long to wait |
| `truce.on-timeout` | `run` | `run` starts the build anyway, `fail` ends it before any goal |
| `truce.report` | `auto` | `auto` prints the peak for agents and for builds that waited, `on` always and with the largest steps, `off` never |

## Limits

- It decides when a build starts. It does not slow down, stop or change a build that is running, and the modules of one build are not held back.
- Containers, such as the ones of Testcontainers and Dev Services, are not part of the measured peak. Once they run, their memory is no longer available, so later builds do notice them.
- A waiting build keeps its own Maven process in memory.
- Memory shared by several processes counts once for each, and a peak shorter than a second can be missed.
- The Maven daemon (`mvnd`) is not tested.

## License

Apache License 2.0.
