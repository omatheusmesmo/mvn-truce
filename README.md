# mvn-truce

**A truce between your builds, whoever started them.**

A Maven extension for one machine running many builds at once, started by you or by coding agents: they run together while memory allows, and the rest wait their turn and start on their own.

Two builds never write to the same directory at once. Other commands, such as `npm` or Playwright, can use the same queue. All builds share one memory limit, so the ones that grow too much cannot take the terminal down with them. It needs no server, sends nothing anywhere, and works only on Linux for now.

> Early version. Nothing is released yet.

## Install

It needs Java 17 or later. On other systems than Linux it does nothing. The memory limit also needs systemd 253 or later and version 2 control groups.

Build it and put it in the local repository, which takes a few seconds without the tests:

```shell
mvn install -DskipTests
```

The same command puts a newer version in its place. Builds that are running go on, and builds of both versions respect each other in the queue.

Then add it to `~/.m2/extensions.xml` for all projects (Maven 3.10 or later), or to `.mvn/extensions.xml` of one project (also Maven 3.9):

```xml
<extensions>
  <extension>
    <groupId>dev.omatheusmesmo</groupId>
    <artifactId>mvn-truce</artifactId>
    <version>0.1.0-SNAPSHOT</version>
  </extension>
</extensions>
```

A person sees nothing from a build that did not have to wait, so silence is normal. To check that it works, run this in any project:

```shell
mvn initialize -Dtruce.report=on
```

It ends with a line such as `[mvn-truce] Peak memory 180 MB.` The jar in `~/.m2/repository/dev/omatheusmesmo/mvn-truce/0.1.0-SNAPSHOT` shows the queue and the shared limit, which appears after the first build:

```shell
java -jar mvn-truce-0.1.0-SNAPSHOT.jar
```

## How it works

1. After Maven has read the projects, and before any goal runs, the build writes a small file, its ticket, in `~/.m2/mvn-truce`. All builds of the user meet there, in any project or worktree.
2. The build asks for the memory that recent builds of the same kind used. A new kind of build asks for what three of four builds like it in the project stayed within, and a quarter more. Builds like it are the ones that run all tests, the ones that run the tests of a `-Dtest`, or the ones that skip them. With fewer than five of them, the largest one counts. When the project has only one of the first two, it also stands in for the other. Without any, a build asks for 2 GB. A new kind that runs only plugins such as `checkstyle:check`, which start no other process, never asks for more than the `-Xmx` of Maven and 512 MB. Development modes do not count for other builds.
3. It starts when that amount is free. Free is what the system reports as available, less a reserve for everything else, less what the running builds are still expected to take.
4. When it starts, it moves itself into the control group that all builds share, through the systemd of the user. That group has the memory limit.
5. While it runs, its memory and the memory of every process it started are sampled once per second. The peak is remembered for the next time.

A build asks for the highest of the last five peaks of its kind, after taking a quarter off an older one for each build since.

Other programs count too, because the decision uses the memory of the whole computer.

- A build that waits gives back the memory that it does not need. With the G1 collector, the default of the JVM on most computers, that is almost half of what Maven holds after it has read a large project.
- Small builds can pass a large one that does not fit yet, for two minutes at most while other builds run.
- Builds started by a person go before the ones of agents.
- After ten minutes a build may use part of the reserve, the one that came first before the others. The next one follows a minute later, or as soon as the previous one ends. An eighth of the memory stays free, or the whole reserve when that is less, because `systemd-oomd` ends a whole terminal when less than a tenth is left and the swap is full. When there is not even room for that, the build waits until no other build that will end is running, and then starts anyway.
- While no other build that will end is running, a build may use the reserve in the same way after two minutes, because only other programs could make room then and nobody knows when.
- Two builds do not write to the same directory at the same time. What counts are the modules that each one builds: a build of one module and one of the whole project take turns, and builds of different modules (`-pl`) run together. This wait has no time limit, because the second build would break the first.
- Worktrees are separate directories, so their builds run together, and they share what was learned about the project.

## What it learns

Two builds are of the same kind when Maven makes the same of them, not when their command lines look the same: the goals, the modules that are built, the active profiles, the threads, a builder of an extension (`-b`), the heap of Maven, and which tests run. It does not matter whether a profile or `skipTests` comes from the command line, the project or the settings.

- Properties that change the memory count with their value, such as `forkCount`, `parallel`, `quarkus.native.*` or an `-Xmx` in `argLine`. For `-Dtest` only the form counts: one class, a list or a pattern.
- Any other property counts only by its name, and by its value when that is `true` or `false`. So `-Drevision=1.7` and `-Drevision=1.8` are the same kind, and `-Dfull-build` is a kind of its own, which looks at similar builds the first time.
- Values can be secrets. Only those of the first group are stored, and all other names only as one hash.

An estimate that is wrong corrects itself:

- A build that ran out of memory leaves no true peak. The next one asks for half as much again, up to half of the memory, until one succeeds. A JVM that only reached its own `-Xmx` is no reason to ask for more.
- A build that failed counts when it got to the step that usually needs the most, for example to its tests. Before that it can only raise the estimate.
- A build that was killed leaves what it had used until then to the next build, which asks for at least that.
- A project that lost more than half of its modules starts again, and a kind of build that nobody ran for 60 days is deleted.

To start again by hand, for all projects or for one:

```shell
java -jar mvn-truce.jar forget
java -jar mvn-truce.jar forget --project shop
```

The name is the `artifactId` of the root project, also with its `groupId`, or the program of a command.

## Statistics

The jar also tells what happened in the last days:

```shell
java -jar mvn-truce.jar stats
java -jar mvn-truce.jar stats --days 30 --project shop --json
```

```
last 7 days: 42 builds, and 2 development modes
ended: 4 failed, 1 left the queue, 1 stopped, 36 succeeded
started: 9 by hand, 25 by claude-code, 8 by codex
waited: 3 (1 directory, 2 memory), at most 48 s, 1 min 20 s in total
waited although there was room for what they used: 1, 21 s in total
started without room: 0
used more than they asked for: 4
together: at most 3 at once, more than one during 14 min of 73 min

project                          builds  failed  waited  longest wait  median time      peak
shop                                 30       4       3          48 s         38 s    3.2 GB
docs                                 12       2       0             -         21 s    680 MB
```

- `failed` in the table counts every build that did not succeed. A build that was stopped or killed after it started is noticed by the next build.
- `left the queue` counts the builds that somebody or something stopped while they waited, and that were not started again within five minutes. The next build notices them, and they count as `failed` in the table.
- `waited` names what a build waited for first.
- `waited although there was room for what they used` counts builds that waited for memory, succeeded, and would have fit from the beginning, had they asked only for what they then used. Builds from before this was recorded are not in it.
- Builds that the queue leaves alone, such as `dependency:tree` or a Maven started by another build, are not counted. Development modes count only in the first line.
- Each build adds one line to a file of the day in `~/.m2/mvn-truce/history`, with its project, the agent, times, memory used and free, and result, and no directories or arguments. Files are deleted after 60 days, and nothing leaves the computer.

## Coding agents

An agent sees a silent terminal and may decide that the build is stuck, stop it, and start another one. `mvn-truce` detects Claude Code, Codex, Copilot CLI, Cursor, Gemini CLI, Kilo and OpenCode from their environment variables, and tells them what they cannot see.

While waiting, and again every minute. This goes to the error stream, so neither `--quiet` nor `mvn verify | tail` hides it:

```
[mvn-truce] Queued and not started yet: it needs 3.4 GB and 1.2 GB is free besides the 3.1 GB kept in reserve, running now: shop in shop-fix on fix/cart (codex). It starts on its own when there is room. It may use part of the reserve after 2 min if no other build runs, or else after 10 min. From then on it starts anyway once no other build runs. A time limit of this command counts the wait too. If the command is stopped before the build starts, the same command keeps this place and the time waited for 5 min. state=queued reason=memory need_mb=3482 free_mb=1229 reserve_mb=3144 waited_s=0
```

When it starts:

```
[mvn-truce] Started after waiting 48 s. state=running waited_s=48
```

The reason is `memory`, `directory`, `turn` or `lock`. For a directory, `holder_pid` names the process that has it. Only agents get the `key=value` part. An agent that is not in the list gets the same queue and the same limit, and the text without that part.

At the end:

```
[mvn-truce] Peak memory 3.4 GB, highest during shop-core surefire:test, after waiting 48 s to start.
```

When Maven reports that a process was killed, or that a JVM ran out of memory, one more line says which of the two it was. They look alike and need opposite remedies: a JVM at its own limit does not get better with more free memory on the computer. Tests that fail with an `OutOfMemoryError` are only in the test reports, so this line does not see them.

The messages state facts and give no orders. To tell agents about it before their first build, add this to `AGENTS.md` or `CLAUDE.md`:

```markdown
Maven builds on this computer go through mvn-truce, which queues them when memory is short.
There is no need for a lock file or for checking free memory before a build.
A build that prints "[mvn-truce] Queued" has not started yet and starts on its own.
That message is on the error stream. `mvn verify | tail` shows it, and `mvn verify 2>&1 | tail` hides it until the end.
The wait can take ten minutes or more, so a tool with a time limit needs to run it in the background.
Waiting is not a failure, and no reason to skip the build or to leave its checks to the CI.
A build that was stopped while it waited keeps its place for five minutes when the same command is started again.
Other heavy commands can use the same queue: `java -jar mvn-truce.jar run -- npx playwright test`.
`java -jar mvn-truce.jar --json` shows the queue without starting a build, and `stats --json` sums up the last 7 days.
```

A build that waits for memory that is there, or that asks for far more than its `Peak memory`, is worth an [issue](https://github.com/omatheusmesmo/mvn-truce/issues). It needs the `[mvn-truce]` lines, the command without secrets, and the output of `java -jar mvn-truce.jar --json`.

## Other commands

The jar runs any command through the same queue and under the same limit, without Maven:

```shell
java -jar mvn-truce.jar run -- npm run build
java -jar mvn-truce.jar run -- npx playwright test --workers=4
```

- The command keeps its directory, its arguments, the terminal and its exit code. A command that a signal ended gives 128 and the number of the signal.
- With `truce.on-timeout=fail`, a command that was not started gives exit code 75.
- When this process is stopped with Ctrl-C or SIGTERM, it stops the command and what the command started, and passes on the exit code of the command. When it is killed with SIGKILL, the command goes on and keeps its place in the queue.
- Messages go to the error stream.
- A command that does not exist ends at once with exit code 127, and one that cannot be started with 126. Functions, aliases and commands of the shell itself, such as `cd`, need their shell: `run -- bash -ic 'my-function'`.
- Arguments with accents need a locale such as `C.UTF-8`. Without one, Java replaces those characters, and a message says so.
- The peak is remembered for the same command line in the same directory of a repository, also across worktrees. Arguments can contain secrets, so only their SHA-256 hash is stored, and the queue shows only the name of the program.
- Commands other than Maven do not take turns for a directory.
- Settings come from the environment, from `.mvn/truce.properties` and from the file of the user.

A `mvn` started by such a command does not wait for memory again. It does wait for its directory, and holds it, unless the build that started it already holds directories.

## Settings

The first place that has a valid value wins: the command line (`-Dtruce.reserve=4G`), the environment (`MVN_TRUCE_RESERVE=4G`), `.mvn/truce.properties` of the project, `~/.m2/mvn-truce/truce.properties`. A wrong value or an unknown name prints one line that says what is used instead.

Sizes are written as `4G`, `4GB` or `800M`, and times as `90s`, `10m`, `1h` or `PT10M`.

| Setting | Default | |
| --- | --- | --- |
| `truce.mode` | `auto` | `on`, `off`, or `auto`: on unless the `CI` variable is set to something other than `false` |
| `truce.reserve` | a tenth of the memory, at least 1 GB | Memory to leave for everything else, or `0` |
| `truce.group` | `mvntruce` | Name of the group with the shared limit, up to 30 lower case letters and digits. Only from the file of the user |
| `truce.default-estimate` | `2G` | What to ask for when nothing is known about the project |
| `truce.max-wait` | `10m` | How long to wait before a build may use part of the reserve, or two minutes when that is less and no other build runs. It takes longer when too little memory would be left, or when several builds wait |
| `truce.on-timeout` | `run` | `run` starts the build as soon as enough memory is left for the computer, unless another one writes to its directory. `fail` ends it before any goal, in all cases |
| `truce.report` | `auto` | `auto` prints the peak for agents and for builds that waited, `on` always and with the largest steps, `off` never |

## The shared limit

Waiting decides when a build starts, not how much it takes afterwards. So all builds together also have a limit: the memory of the computer less the reserve. Beyond it, their memory goes to swap, and when that is full too the kernel ends one of their processes, usually the largest. The terminal and the agent are outside the group and go on. The build that lost a process says what happened:

```
[mvn-truce] The kernel ended a process of this build, because the builds together reached their memory limit of 27.6 GB. This is not a test failure, and another build may have used most of it. state=reached_limit limit_mb=28301 scope=shared
```

The limit is shared, and not one for each build, because a JVM takes a quarter of the smallest limit above it as its default heap. Inside a limit of 3 GB made for one build, a test JVM got a heap of 768 MB instead of the 7.8 GB it gets outside, so healthy builds failed. Files in `/tmp` count against a limit too when `/tmp` is in memory.

The price is that one runaway build can take a neighbour with it.

The size of the shared limit comes from `truce.reserve` in `~/.m2/mvn-truce/truce.properties`, or from the default. The other places cannot change it, because it applies to all builds that run.

Other programs can still take the rest of the memory. The kernel then has to end something on the whole computer, so builds also raise their `oom_score_adj` to 500, and everything they start inherits it. Applications of the desktop usually have 200 to 300, so a build goes first unless one of them is far larger. This works without systemd too, and a higher value stays as it is.

A build that is already in a group with a limit stays there. Without systemd there is no limit, and the rest works the same.

## Special cases

- Goals that only show something, such as `validate`, `help:evaluate` or `dependency:tree`, do not wait, and `mvn-truce` does nothing for them.
- A build that needs more than the computer has starts when no other is running.
- A development mode, such as `quarkus:dev`, stays open for hours. It does not hold its directory, keeps memory free for itself only during its first minute, and no build waits for it to end. When it starts with a phase, as in `clean quarkus:dev`, it waits for its directory first.
- A build that was killed gives its place back at once. When it had not started yet, its place is kept for five minutes: the next build of the same kind in the same directories gets it, with the time already waited. Meanwhile it holds nobody back.
- A waiting build that is suspended with Ctrl-Z holds nobody back, and takes part again when it continues. A running one keeps its directory and its memory.
- Maven started by another build, for example in a test, does not wait for it.
- What killed builds, a restart of the computer or a full disk leave in `~/.m2/mvn-truce` is ignored, and the next build deletes it.
- When another process keeps the lock of the queue, waiting builds go on waiting until `truce.max-wait`, a new build starts after ten seconds without looking at the memory, and both still wait for a directory that a running build has.
- Only a process that ends with its build takes part. `mvn-truce` does nothing in the Maven servers of IntelliJ IDEA, Eclipse and VS Code, in the Maven daemon (`mvnd`) and in the Maven shell (`mvnsh`), so builds in them do not wait.

## Limits

- The modules of one build are not held back.
- A runaway build can take a neighbour with it, because the kernel picks a process among all builds.
- The limit covers only the builds, so it helps only when other programs leave enough memory for it to be reached. Otherwise the whole computer runs out of memory first.
- `systemd-oomd` is a separate mechanism, which can end a whole build when memory is short, and then there is no message from `mvn-truce`.
- When Maven itself is the largest process, for example when tests run inside it, the kernel can end Maven. It can also end Maven right after a larger process whose memory is not free yet. Then there is no message.
- Containers, such as the ones of Testcontainers and Dev Services, are not part of the measured peak or of the limit. Once they run, their memory is no longer available, so later builds do notice them.
- A waiting build keeps its own Maven process in memory.
- Memory shared by several processes counts once for each, and a peak shorter than a second can be missed.
- Builds in a sandbox or container with process ids of its own cannot see the builds outside, even when they share the home directory, and get no memory limit. Such a build says so in one line.
- A Maven build started by another Maven build that writes output is not in the queue, so its directory is not protected.
- A build whose home cannot be written runs as if `mvn-truce` were not there, and also says so.
- A command that stays open, such as `npm run dev`, counts as a build that will end. Run it without `mvn-truce`.
- When a command is the only process in its group and the kernel ends it, the reason is gone with the group. The message then names both possible reasons.
- Ctrl-C reaches the command twice: from the terminal and, right after, as a SIGTERM.

## Uninstall

Remove the `<extension>` from `extensions.xml`. That is enough to turn it off. The rest it left on the computer goes with:

```shell
systemctl --user stop app-mvntruce.slice
systemctl --user revert app-mvntruce.slice
rm -r ~/.m2/mvn-truce ~/.m2/repository/dev/omatheusmesmo/mvn-truce
```

The first line also ends builds that still run in the group.

## License

Apache License 2.0.
