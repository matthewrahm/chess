# Phase 6 pass-off

Implementation and local verification are complete on `main`. Course grading and
the TA demonstration are separate remaining steps. The current
[course schedule](https://github.com/softwareconstruction240/softwareconstruction/blob/fdf99424d3ba4f4322cfbe65102f1a8369c136e9/schedule/schedule.md)
lists **December 4, 2026**; no section-specific LMS cutoff has been checked.

## Start the application

Use Java 21, local MySQL, and the existing untracked
`server/src/main/resources/db.properties`. From the repository root:

```sh
mvn -DskipTests package
java -jar server/target/server-test-dependencies.jar
```

In three separate terminal tabs, each from the repository root:

```sh
java -jar client/target/client-test-dependencies.jar 8080
```

Register or log in as three distinct users. Create a game, use `play` to join
White and Black, and `observe` for the third client. Choose the displayed game
number, which is not necessarily its database ID. Passwords are hidden when
running in a real terminal. Use a terminal supporting ANSI colors.

## Demonstration

1. Check connection notices and board orientation: White and the observer see
   White at the bottom; Black sees Black at the bottom. Run `help` and `redraw`.
2. On any client run `highlight`, then `e7`. Its square is yellow; e6/e5 are green.
   This works before Black's turn and does not change other screens. Coordinates
   stay absolute even when Black's board is rotated.
3. As White try `move`, `e2`, `e5` (rejected), then `move`, `e2`, `e4` (accepted).
   All boards update and other participants receive the named move notice.
   Try moving as the observer and out of turn. Use `cancel` to abandon input.
4. Use `leave` as each role and check the notice on remaining clients. A player's
   seat becomes available; an observer changes neither seat. Rejoin and verify
   that the saved position is retained.
5. Run `resign`, answer `no`, then run it again and answer `yes`. All participants
   receive the resignation notice; the player stays in the game view. Further
   moves are rejected. `redraw` shows game over. Observers cannot resign.
6. In a new game, play f2–f3, e7–e5, g2–g4, d8–h4. All clients receive the
   checkmate notice and cannot move afterward.
7. For a short promotion demo in another new game, alternate a2–a4, b7–b5,
   a4–b5, h7–h5, b5–b6, h5–h4, b6–b7, h4–h3, b7–a8. At the last move choose
   queen, rook, bishop, or knight. Full names and q/r/b/n are accepted.
8. Stop/restart the server during an unfinished game, then enter `reconnect` on
   existing clients. Their seats and saved position survive. `disconnect` returns
   to the lobby while retaining the seat; it is deliberately distinct from leave.

Asynchronous boards/notices restore the current prompt and preserve input bytes.
With the standard terminal reader, partially typed text remains on the earlier
line rather than being echoed again after an update. Finish typing normally, or
submit `cancel` at a move prompt. This visual limitation was reproduced in a real
pseudo-terminal; `red` + an incoming move + `raw` still executed `redraw` correctly.

## Repeatable verification

Use a new output directory for each run. These scripts isolate SQL verification
and remove their temporary database; they do not clear development data.

```sh
python3 scripts/verify_tests.py --phase 6 --output /tmp/chess-phase6-full
mvn -DskipTests package
python3 scripts/verify_packaged_client.py --output /tmp/chess-phase6-lobby
python3 scripts/verify_packaged_gameplay.py --output /tmp/chess-phase6-gameplay
```

The gameplay rehearsal launches three simultaneous executable clients, checks
their transcripts, and saves server logs. It covers local highlights, invalid
actions, asynchronous input, restart recovery, all eight color/promotion choices,
check/checkmate/stalemate, cancelled/confirmed resignation, leave/rejoin, and
durable ended games. Its Java fixture seeds short endgames only in a catalog
whose generated name matches the rehearsal-owned database. It adds no production
endpoint and never modifies official tests.

Maven `verify` runs functional tests and the retained 80% SQL-package and
ServerFacade line-coverage gates. Course Checkstyle is a separate command, not a
Maven gate. `verify_tests.py --grader-libs <directory> --grader-java <java>` is a
separate public-runner check: it packages with tests skipped, then runs only the
18 Phase 6 WebSocket cases. It does **not** replace the full-suite command above.

## Rubric review and evidence

The current [gameplay rubric](https://github.com/softwareconstruction240/softwareconstruction/blob/fdf99424d3ba4f4322cfbe65102f1a8369c136e9/chess/6-gameplay/gameplay.md)
and [quality rubric](https://github.com/softwareconstruction240/softwareconstruction/blob/fdf99424d3ba4f4322cfbe65102f1a8369c136e9/instruction/code-quality-rubric/code-quality-rubric.md)
were rechecked December 3. See [the current sanity audit](phase6-plan.md#december-3-sanity-audit)
for test counts, coverage, source revisions, report locations, and commit history.

| Category | Local evidence | Remaining external check |
| --- | --- | --- |
| Git history prerequisite | 14 implementation milestones across seven days, plus the Dec 3 verification commit | Deployed grader history validation |
| Automated pass-offs (50) | 942 full-suite tests and 18/18 independent public-runner cases; official sources verified | Course auto-grader result |
| Functionality (75, all-or-nothing) | Three-client JAR rehearsal and terminal check of the required commands and game completion | TA demonstration/acceptance |
| Quality (30) | All 83 production Java files reviewed again; course Checkstyle passes | Course quality grade |
| Coverage (retained regression gates) | SQL 166/171 (97.08%); ServerFacade 92/92 (100%); both 80% gates pass | Not a separate Phase 6 coverage category in the inspected grader |

The quality review included previous-phase production code: chess rules and move
calculators; shared models/requests/results/protocol; SQL/memory storage; HTTP
handlers/services; socket authorization and ordered delivery; HTTP/client session
management; console parsing, rendering, and sanitization. Naming and packages
follow these responsibilities. Shared move/square parsing avoids duplicated logic;
database and network resource lifetimes are bounded. The final cleanup removed
an unused private escape constant, duplicate request cleanup, and an unnecessary
position allocation, and replaced fully qualified inline types with imports.
Tests specifically verify absolute highlight coordinates after rotation, malformed
optional flags, failed confirmations, timeout/disconnect behavior, and obsolete
callbacks. This review and passing tests do not guarantee a particular grade.

Optional gameplay protocol extensions are documented in
[the milestone 13 handoff](phase6-plan.md#november-30-gameplay-commands) and defined
by `LeaveCommand`, `NotificationMessage`, and `GameplaySession`. The course's
supplied base classes and expected message counts remain unchanged.

Next: submit the pushed revision to the [course grader](https://cs240.click/),
review its actual feedback, and demonstrate the application to a TA. Neither
remote grading nor TA acceptance has been performed by this local verification.
