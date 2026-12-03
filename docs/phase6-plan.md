# Phase 6: live gameplay plan

Planning baseline: November 17, 2026, `main` at `4396ff4`.
Milestones 1–14 are implemented: protocol, durable snapshots, the validated
WebSocket endpoint, player/observer connections, validated saved moves, and
check/checkmate/stalemate notifications with durable game completion, leaving,
and resignation. Official WebSocket pass-offs and the client connection/session
foundation are implemented. The console loads live boards and can reconnect.
Move/promotion input, local highlighting, confirmed resignation, and explicit leave
are implemented. Packaged rehearsal, whole-production quality review, and local
verification are complete. Course grading and TA acceptance remain external steps;
see [the pass-off guide](phase6-passoff.md).

## Sources and starting point

- [Gameplay requirements](https://github.com/softwareconstruction240/softwareconstruction/blob/3b24b24e02a70a4b9c3111e74a7dabaebe009d32/chess/6-gameplay/gameplay.md)
- [Setup](https://github.com/softwareconstruction240/softwareconstruction/blob/3b24b24e02a70a4b9c3111e74a7dabaebe009d32/chess/6-gameplay/getting-started.md)
- [TA tips](https://github.com/softwareconstruction240/softwareconstruction/blob/3b24b24e02a70a4b9c3111e74a7dabaebe009d32/instruction/chess-tips/chess-tips.md#phase-6---gameplay)
- [Quality rubric](https://github.com/softwareconstruction240/softwareconstruction/blob/3b24b24e02a70a4b9c3111e74a7dabaebe009d32/instruction/code-quality-rubric/code-quality-rubric.md)
- Starter revision: `d3ffc6639e2d78d0e88b3fe899936b995d8614e1`. All four local
  Phase 6 starter Java files match that revision byte-for-byte.

At the planning baseline, existing HTTP authentication, game creation/listing/joining, SQL persistence,
chess rules, and board rendering provide the foundation. At that baseline, `Server` had no `/ws`
route. `ConsoleClient` originally drew the initial board and tracked only its
perspective; milestone 11 now connects it to saved live state. `GameData` contains a
`ChessGame`; `GameJson` already persists that game's complete JSON. There was no
durable resignation marker before milestone 2. Tyrus dependencies already exist in both modules.

Phase 5's November 11 verification recorded 710 passing tests. That is historical
evidence, not a Phase 6 result. Remote grading and TA acceptance remain separate.

## Architecture and interfaces

Preserve the existing three modules, HTTP facade, board appearance, and account
flows. Add focused gameplay components rather than putting socket callbacks and
game rules into `ConsoleClient` or `Server`.

- **Shared protocol (implemented):** supplied base classes and typed move/load/
  error/notification classes are in `shared/src/main/java/websocket`. The supplied
  base classes are unchanged. `ProtocolSerializationTests` checks the wire fields,
  payload separation, promotion choices, and JSON round trips.
- **Server (all four gameplay commands implemented):** `/ws` is registered with Javalin.
  `GameplayHandler` validates commands through `GameCommandReader`, and
  `GameplayService` authenticates each command against current storage.
  `GameConnections` binds each socket to one username/game and queues ordered
  messages through `GameConnection`. CONNECT loads a detached saved game and
  announces the stored player color or observer role to other game subscribers.
  Repeated CONNECT refreshes state without another announcement. Disconnect
  removes subscriptions while retaining seats; reconnect does not require HTTP
  rejoin. MAKE_MOVE validates the subscribed player, ownership, turn, legal move,
  and saved end state under the HTTP join storage lock. A successful save sends
  LOAD_GAME to all game subscribers and a named move notice to everyone except
  the requester. Check/checkmate/stalemate then produces one status notice to
  everyone in the game, including the mover. LEAVE clears the stored player seat, unsubscribes the departing socket, and
  notifies only remaining subscribers. Observer departure does not write storage.
  Failed persistence retains the seat and subscription for retry. RESIGN validates
  current player ownership, persists game over, and notifies every subscriber once
  while retaining seats and subscriptions; observers and ended games are rejected.
- **Persistence (implemented foundation):** `ChessGame.endGame()` records a
  `gameOver` flag in the existing JSON; `isGameOver()` reads it and `makeMove()`
  rejects further moves once set. Old JSON defaults to false. `ChessGame.copy()`
  and `GameData.copy()` preserve board, turn, special-move history, and end state.
  Memory storage now copies on reads/writes, matching SQL isolation, and
  `LoadGameMessage` captures a detached snapshot. The resignation service
  invokes `endGame()` before persisting. MAKE_MOVE now marks
  checkmate/stalemate ended before saving; later moves are rejected after reload
  as well as during the current session. Seats remain occupied.
- **Atomicity:** initially use the same store monitor as HTTP `joinGame` for
  read/check/update operations. Work on a detached game copy so failed writes
  cannot mutate memory storage. Prepare immutable event snapshots only after
  persistence succeeds and enqueue them in commit order. Serialize socket writes;
  never perform blocking network sends while holding the storage monitor.
- **Client transport/session (implemented):** `client.gameplay.WebSocketCommunicator`
  implements `GameplayTransport`, owns a JDK HTTP/WebSocket connection to `/ws`,
  bounds connection/write waits, serializes writes, assembles fragmented text,
  and decodes typed messages. Invalid/oversized/binary messages close the connection
  with a safe error. Closing transport retains player seats; it never sends LEAVE.
  `GameplaySession` owns game ID, role, perspective, and detached state snapshots.
  Each connection attempt has a generation; obsolete messages/errors/close events
  cannot update a reconnected or closed session. `GameplayView` now connects it to
  the console, waits up to five seconds for the initial LOAD_GAME, redraws on live
  updates, and sanitizes remote text. A failed load retains a reconnectable view.
- **Console:** continue using the existing renderer, with optional selected-square
  and legal-destination highlights. Translate algebraic coordinates into the
  existing 1-based `ChessPosition` rows/columns. Promotion accepts queen, rook,
  bishop, or knight. Reuse `DisplayText` when rendering remote text.

### Wire contract (all four commands implemented)

Every command carries `commandType`, `authToken`, and integer `gameID`.
`MAKE_MOVE` also carries `ChessMove move`. Authenticate each command against
current storage and check the session's game subscription and player identity.
Observers may connect, highlight locally, and leave; they cannot move or resign.

| Command | Successful behavior |
| --- | --- |
| `CONNECT` | Send `LOAD_GAME` to requester; notify other subscribers of username and player color or observer role. |
| `MAKE_MOVE` | Validate ownership, turn, move, and game status; persist; send `LOAD_GAME` to everyone and move notification to others. Send check/checkmate/stalemate notifications to everyone when applicable. |
| `LEAVE` | Clear the player's seat if applicable, persist, unsubscribe, and notify others. Observers unsubscribe without changing seats. |
| `RESIGN` | Persist game over and notify everyone; retain seats and subscriptions. Reject observers and already-finished games. |

`LOAD_GAME` contains `game` (implemented type: `ChessGame`), `ERROR` contains
`errorMessage` beginning with `Error:`, and `NOTIFICATION` contains `message`.
Resignation adds the optional boolean `gameOver` to its existing notification.
`LeaveCommand` optionally requests a saved-departure socket close (details below);
the supplied base command behavior and JSON message counts are unchanged.
Invalid actions send an error to
the requester only, with no mutation or broadcasts. Preserve the expected message
counts; do not invent extra acknowledgement messages.

Players use HTTP join before connecting. Observers connect directly without HTTP
join. Enter the game view after receiving `LOAD_GAME`, and redraw that actual
state. `leave` returns to the lobby; replace Phase 5's seat-preserving `back`
behavior with an explicit leave action. Resign requires confirmation and retains
the game view. Unexpected transport loss closes subscriptions without silently
forfeiting or releasing seats. Define an explicit reconnect path for a previously
joined player, including HTTP-join-success/WebSocket-connect-failure recovery.

## Implementation milestones

The agreed target is **14 meaningful implementation/test commits across seven
distinct workdays**, normally two completed milestones per day. Spread those
workdays across roughly two weeks, ahead of the December 4 assignment
deadline. Commit and push each milestone when its work and checks are complete.
These are planned work sessions, not completed commits or scheduled automation.

The course requires at least 12 GitHub commits spread over the assignment period.
Its Phase 6 rubric does not specify a numeric day minimum. The public autograder's
[commit-verification documentation](https://github.com/softwareconstruction240/autograder/blob/ef1910bf7960de637c6f65373f21c29af4ebf35b/docs/git-commit-verification.md)
describes an original baseline of three distinct days and notes that thresholds
can vary by phase. The deployed Phase 6 day setting has not been verified. Seven
workdays is our planning target, not a claim about that setting. The official
[Fall 2026 schedule](https://github.com/softwareconstruction240/softwareconstruction/blob/3b24b24e02a70a4b9c3111e74a7dabaebe009d32/schedule/schedule.md)
lists **Friday, December 4, 2026** as the Phase 6 due date. It does not specify a
cutoff time; no section-specific LMS override has been checked. The following
dates are work targets, not automatically scheduled sessions.

| Workday / target date | Planned commits |
| --- | --- |
| 1 / Nov 17 | 1–2: protocol and durable game state |
| 2 / Nov 18 | 3–4: WebSocket endpoint and connecting |
| 3 / Nov 19 | 5–6: moves and terminal-state notifications |
| 4 / Nov 20 | 7–8: leaving and resignation |
| 5 / Nov 24 | 9–10: official integration tests and client transport |
| 6 / Nov 28 | 11–12: live board and move/promotion input |
| 7 / Nov 30 (completed early) | 13–14: gameplay commands and final verification |

Target December 2–3 for remaining fixes, grading, and the TA demonstration.
Fourteen is the planned milestone count; necessary follow-up fixes may add commits.

| # | Deliverable and verification |
| --- | --- |
| 1 | **Complete Nov 17:** protocol classes, typed messages, and 12 serialization cases; all 183 shared tests pass. |
| 2 | **Complete Nov 17:** durable game-over state, detached copies, and 15 lifecycle/isolation tests; full suite 737 passing. |
| 3 | **Complete Nov 18:** `/ws`, strict parsing, current-token authorization, connection tracking, ordered asynchronous replies, and 27 network tests. |
| 4 | **Complete Nov 18:** CONNECT, saved-state loading, player/observer roles, game isolation, identity binding, and reconnects; 13 additional network tests. |
| 5 | **Complete Nov 19:** MAKE_MOVE, strict move parsing, ownership/turn/legal-move validation, persistence, scoped ordered broadcasts, failed-save recovery, and competing-move protection. |
| 6 | **Complete Nov 19:** check/checkmate/stalemate notifications, durable completion, reconnect/reload rejection, all four promotions, and failed terminal-save isolation. |
| 7 | **Complete Nov 20:** LEAVE, player seat release, observer unsubscribe, replacement players, failed-save retry, authorization, ended-game preservation, and SQL/server restart persistence. |
| 8 | **Complete Nov 20:** RESIGN, player-only authorization on either turn, retained seats/subscriptions, scoped notification counts, failed-save retry, repeat/move rejection, SQL/server restart durability, and competing resignations. |
| 9 | **Complete Nov 24:** activate unchanged official WebSocket tests/helpers; all 18 pass in the full suite and the standalone public grader runner against disposable storage. |
| 10 | **Complete Nov 24:** client communicator and session with typed messages, bounded transport operations, detached snapshots, reconnects, close/error handling, and stale-event protection. |
| 11 | **Complete Nov 28:** play/observe use saved live boards, redraws and notices arrive while waiting for input, both perspectives work, and reconnect handles dropped/failed/timed-out connections without another seat claim. |
| 12 | **Complete Nov 28:** algebraic move input, all four promotions, cancellation/EOF, role/turn checks, server-validated moves, and stale-input detection during asynchronous updates. |
| 13 | **Complete Nov 30:** local highlighting for either team and observers, confirmed resign, saved departure before lobby transition, help, and failed-save retry tests. |
| 14 | **Complete Nov 30:** simultaneous packaged-client rehearsal, confirmation/rotation regressions, whole-source quality review, test wait fix, and Phase 6 pass-off guide. |

Milestone 9 may temporarily expose failures; resolve them before declaring that
milestone complete. Do not disable or rewrite official tests to obtain a pass.

## Completion gates

1. Recheck current official test revisions and keep custom tests separate. The
   inspected `WebSocketTests` starts its own server on an available port; use its
   lifecycle rather than starting a conflicting development instance.
2. Run the full suite against disposable SQL storage, retain existing coverage
   gates, and extend verification tooling for Phase 6's actual grader selection.
3. Test concurrent moves, cross-game isolation, rejected commands, storage
   failures, disconnects, and persistence across real server restarts.
4. Rehearse executable JARs with White, Black, and an observer: legal/illegal
   moves, promotion, all orientations, highlights, leave/rejoin, resignation,
   check/checkmate/stalemate, and closed connections. Inspect actual terminal
   output and server logs, including asynchronous prompt behavior.
5. Review the entire graded production scope for naming, decomposition,
   readability, and package structure; run official Checkstyle separately.
6. Confirm real commit history, submit through the course grader when authorized,
   and complete the TA demonstration. Automated tests (50), functionality (75,
   all-or-nothing), and quality (30) are separate grading categories.

The current course links named "checklist" and "common problems" point to
anchors absent from the current tips file. Use the gameplay rubric and the
available Phase 6 checklist, and recheck those links before pass-off.

**Next concrete step:** submit the pushed revision to the course grader when authorized, inspect its feedback, and arrange the TA demonstration. No remote Phase 6 grade or TA acceptance has been recorded.

## November 20 verification

Rechecked the current course schedule and gameplay specification at revision
`529548a855e8ed3f34debbe877c35f662c366ff3`: Phase 6 is still due December 4,
with no cutoff time stated. All four official Phase 6 starter Java files match
current starter revision `d3ffc6639e2d78d0e88b3fe899936b995d8614e1`.

Milestone 7 adds six real-WebSocket leave cases and one SQL/server restart case.
Course Checkstyle passes across all three modules
(`/tmp/chess-phase6-nov20-leave-quality.log`).
The disposable-database full build passes all 820 tests with no failures or skips;
SQL coverage is 166/171 lines (97.08%), and ServerFacade coverage is 90/90 (100%).
Reports: `/tmp/chess-phase6/nov20-leave`. Official Phase 6 pass-offs remain staged
for milestone 9; these results do not establish full Phase 6 readiness.

Milestone 8 adds six network resignation cases, a SQL/server restart case, and
a concurrent-resignation case. A successful resignation sends only NOTIFICATION
to all game subscribers; no extra LOAD_GAME or acknowledgement was introduced.
Course Checkstyle passes across all production modules
(`/tmp/chess-phase6-nov20-resign-quality.log`).
The final disposable-database build passes all 828 tests with no failures or skips;
SQL coverage remains 166/171 (97.08%) and ServerFacade coverage remains 90/90 (100%).
Reports: `/tmp/chess-phase6/nov20-resign`. Both verification runs removed their
temporary database/accounts and left the development database unchanged.
Today's completed milestones bring the Phase 6 history to 8 of 14 planned commits
across four workdays. Client gameplay, official Phase 6 integration, remote grading,
and the TA demonstration remain for later milestones.

## November 24 verification

Milestone 9 activates the official `passoff.server.WebSocketTests` and
`TestFactory` unchanged. All four starter Java files match current starter
revision `d3ffc6639e2d78d0e88b3fe899936b995d8614e1`; both activated files also
match current public grader revision `ef1910bf7960de637c6f65373f21c29af4ebf35b`.
No server fixes were needed. The full disposable-database build passes 846 tests,
including all 18 official WebSocket cases, with no failures, errors, or skips.
SQL coverage remains 166/171 (97.08%); ServerFacade remains 90/90 (100%).
Course Checkstyle passes across all production modules.

`scripts/verify_tests.py --phase 6 --output <new-directory>` now requires the
WebSocket report and rejects missing/skipped/failed tests, retaining both existing
coverage gates. Missing, successful, and skipped-report paths were checked.
With `--grader-libs` and `--grader-java`, it runs the public JUnit runner selecting
`passoff.server.WebSocketTests`: the public grader compiles only current-phase
pass-offs, whereas this checkout retains earlier tests in the same package.
That independent runner also passes all 18 cases. Phase 6 has no separate unit
coverage rubric in the inspected public grader; retained coverage gates are
regression checks. This is local verification, not a remote grading submission.
Reports: `/tmp/chess-phase6/nov24-official`,
`/tmp/chess-phase6/nov24-official-grader`, and
`/tmp/chess-phase6/nov24-official-quality.log`.

### Client interface for the next milestone

- `new GameplaySession(port, gameID, authToken, role, listener)` establishes the
  session identity; `connect()` opens the socket and sends CONNECT. It returns
  after writing, not after server authorization: only a LOAD_GAME callback moves
  the snapshot from CONNECTING to ACTIVE. Players must HTTP-join first; observers
  connect directly. Connection/write failures throw `ServerException` and also
  notify the listener when the connection becomes unavailable.
- `Listener.onMessage(Snapshot, ServerMessage)` receives the shared typed
  `LoadGameMessage`, `ErrorMessage`, or `NotificationMessage`.
  `onDisconnect(Snapshot, String)` reports connection loss; a disconnected session
  retains its last board and can reconnect without another HTTP join.
  Initial server rejection closes the connection; errors after activation retain
  the session. All callbacks are serialized with session changes. Handlers should
  update state/output promptly and avoid blocking network work inside callbacks.
- `snapshot()` returns game ID, role, perspective, status, and a defensive game
  copy. `close()` permanently invalidates the session and suppresses late
  callbacks without releasing a seat. Close an old session before replacing it.
  Apply `DisplayText.singleLine` to remote text when connecting console output.
- `GameplayTransport.send(UserGameCommand)` supports all four shared wire commands.
  Session-level move/leave/resign APIs and user prompts remain for milestones
  12–13. Preserve server acknowledgement behavior: LEAVE has no success reply;
  RESIGN sends a notification, not LOAD_GAME. Do not infer a server-confirmed
  transition merely because a socket write succeeded.

Milestone 10 adds 28 client cases covering typed decoding, malformed payloads,
all four command wire formats, fragmented/oversized/binary messages, server
closure, connection refusal, lifecycle failures, close-during-connect, stale
callbacks, detached snapshots, and real server player/observer updates and
seat-preserving reconnects. The final disposable-database `--phase 6` build
passes 874 tests, including all 18 official WebSocket cases, with no failures,
errors, or skips. SQL coverage is 166/171 (97.08%); ServerFacade is 90/90 (100%).
Course Checkstyle passes across all production modules. Reports:
`/tmp/chess-phase6/nov24-client` and
`/tmp/chess-phase6/nov24-client-quality.log`.
Both full builds and the standalone runner removed their temporary database and
account. Development data was untouched. The two Nov 24 commits complete
milestones 9–10, bringing Phase 6 to 10 of 14 planned commits across five days
on `main`. Console gameplay, packaged multi-client rehearsal, remote grading,
and the TA demonstration remain outstanding.

## November 28: live console

`ServerFacade.gameplay(...)` creates a session for the same server/port as HTTP.
`GameplayView` owns its lifecycle and rendering; `ConsoleInput.showEvent(...)`
serializes each asynchronous board/notice with output and restores the active
prompt without consuming input. Play skips a second HTTP join when the displayed
seat already belongs to the logged-in user. Observers never HTTP-join.
`reconnect` reloads the saved state without another HTTP join. Socket failures or
a five-second initial-load timeout keep the seat and offer retry; timeout calls
`GameplaySession.disconnect()` to invalidate late callbacks while permitting a
new attempt. Logout, back, quit, and EOF close the old view/socket.

The existing seat-preserving `back` command remains temporarily; milestone 13
will replace it with explicit LEAVE. Move input, highlights, and resignation UI
are not part of milestone 11. Blocking stdin remains in use; asynchronous output
restores the prompt but cannot redraw partially typed terminal echo. Input bytes
are preserved. Full packaged terminal rehearsal remains a milestone 14 gate.

Eight new real-console/network cases cover saved boards for both players and an
observer, three-client broadcasts, reconnect after server restart, HTTP-join then
socket failure or initial-load timeout, remote control-character sanitization,
and old-view cleanup. Earlier custom console assertions now expect current board
state and own-seat reconnect; official tests are untouched and match current
starter revision `d3ffc6639e2d78d0e88b3fe899936b995d8614e1`.

An initial full run encountered a 404 during an unchanged server leave test's
HTTP setup. The targeted leave suite passed on rerun; no server behavior was
changed. Its fixture assertion now includes response text to make any recurrence
inspectable. A new recovery fixture initially used an unavailable JSON mapper;
it now serializes with the project's Gson. These failed runs are retained under
`/tmp/chess-phase6/nov28-live-initial` and the targeted logs.

Milestone 11 final checks: the full disposable-database build passes **882 tests**
with no failures, errors, or skips, including 18/18 official WebSocket tests.
SQL coverage is 166/171 (97.08%); ServerFacade is 92/92 (100%). Course Checkstyle
passes across all production modules. Reports: `/tmp/chess-phase6/nov28-live`
and `/tmp/chess-phase6/nov28-live-quality.log`. The earlier setup failure did not
recur in the targeted or final full run; its cause was not established.

### November 28: move input

`move` prompts for absolute algebraic from/to squares (independent of board
perspective), with case/whitespace normalization and cancellation at each prompt.
Pawn moves to the final rank require queen, rook, bishop, or knight (full name
or q/r/b/n). Invalid input reports a useful error; EOF closes the client without
sending a partial move. The server remains authoritative for move legality and
persistence; the client never changes its board speculatively.

`GameplaySession.movePosition()` returns a defensive snapshot only for an active
player on their turn. `Snapshot.revision` increments on each LOAD_GAME;
`makeMove(move, expectedRevision)` rejects input collected before a newer board
arrived, then checks active/player/turn/end state again before writing the typed
command outside the session lock. A concurrent change after this local check is
still validated by the server. Session-level leave/resign remain unimplemented.

Added 41 cases: 25 input-parser cases, two session cases, and 14 console/network
cases. These cover both players plus an observer, invalid/illegal moves, all four
promotions for both colors, cancellation/EOF, dropped connections during entry,
and updates arriving during destination and promotion prompts. Tests confirm
that rejected input cannot overwrite another session's completed move.
The live-console server setup is shared in `LiveGameFixture`.

Milestone 12 final checks: **923 tests pass**, with no failures, errors, or skips,
including all 18 official WebSocket tests. SQL coverage remains 166/171 (97.08%);
ServerFacade remains 92/92 (100%). Course Checkstyle passes across all production
modules. Reports: `/tmp/chess-phase6/nov28-moves` and
`/tmp/chess-phase6/nov28-moves-quality.log`. Disposable database/accounts were
removed; development data was untouched. The two November 28 commits complete
milestones 11–12 on `main`: **12 of 14 planned commits across six workdays**.
Final functionality/quality review, packaged rehearsal, remote grading, and TA
pass-off remain outstanding. Local results do not establish full Phase 6 readiness.


## November 30: gameplay commands

Milestone 13 adds `highlight`, `resign`, and `leave` with complete help.
Highlights are local, independent of turn and role, and cleared by a new board.
Resignation requires yes/y confirmation, remains in the game view, and marks all
clients ended. Explicit leave returns to the lobby only after server confirmation;
`disconnect` replaces the temporary `back` command and retains the seat.

Two optional protocol extensions preserve supplied base types and message counts:
`LeaveCommand.closeAfterLeave=true` requests a normal socket close with the shared
`CLOSE_REASON` only after persistence and unsubscribe. Ordinary LEAVE still leaves
the transport reusable. Resignation's existing NOTIFICATION includes
`gameOver=true`; other notifications omit that field. Client requests wait up to
five seconds outside session/socket locks. Errors retain the game for retry;
timeouts disconnect and request a reload instead of claiming success.

Ten new console/network cases cover all three roles, either player's resignation,
cancellation, observer rejection, opponent highlights, no remote highlights,
seat release/rejoin, ended-state preservation, and failed-save retry.
The full isolated build passes **933 tests**, zero failures/errors/skips, including
**18/18 official WebSocket tests**. SQL coverage: **166/171 (97.08%)**;
ServerFacade: **92/92 (100%)**. Course Checkstyle passes all production sources.
Reports: `/tmp/chess-phase6/nov30-commands` and
`/tmp/chess-phase6/nov30-commands-quality.log`. Temporary SQL resources were removed.

Current course revision: `632ef8237e7c860aa5a4037958769ebd3435441a`.
All four Phase 6 starter Java files still match current starter revision
`d3ffc6639e2d78d0e88b3fe899936b995d8614e1`; public grader revision remains
`ef1910bf7960de637c6f65373f21c29af4ebf35b`. Official tests were not modified.
This completes 13 of 14 milestones on `main`; packaged rehearsal, final quality
review, remote grading, and TA acceptance are still separate outstanding checks.


## November 30: final verification

Milestone 14 completes the planned implementation on `main`: **14 commits across
seven actual workdays, November 17–30**. The final source includes nine additional
confirmation/parsing/rotation cases and a corrected custom console wait. Official
sources remain unchanged and match the current starter and public-grader revisions
recorded above; both grader test files were compared byte-for-byte as well.

| Check | Result / evidence |
| --- | --- |
| Full disposable-database build | **942 passed**, zero failures/errors/skips; `/tmp/chess-phase6/nov30-final-verified` |
| Official WebSocket cases | **18/18** in the full suite and independent public JUnit runner; `/tmp/chess-phase6/nov30-final` |
| SQL line coverage | **166/171 (97.08%)**, retained 80% gate passes |
| ServerFacade line coverage | **92/92 (100%)**, retained 80% gate passes |
| Production Checkstyle | Pass; `/tmp/chess-phase6/nov30-final-quality.log` |
| Packaged lobby | Pass; `/tmp/chess-phase6/nov30-packaged-lobby` |
| Final packaged gameplay | Pass with clean server logs; `/tmp/chess-phase6/nov30-final-packaged` |
| Real terminal check | Both orientations, highlight positions/colors, hidden password entry, live move, partial command across an update, resignation, leave and clean exits checked |
| Remote grading / TA | **Not performed**; local checks do not establish the awarded grade |

The initial final-suite run had one custom `LiveConsoleTests` timing failure:
it waited for the turn label then inspected the board before rendering finished.
The test now waits for the complete expected board on all three clients. No
production change or official-test modification was needed. That failed run is
retained at `/tmp/chess-phase6/nov30-final-suite`; its missing client coverage
report resulted from Maven stopping at the test failure before the report goal.
The corrected full run produced both coverage reports and passed. No test-version
or package-discovery warnings remain unexplained in these runs.

The packaged rehearsal covers both players and an observer, all commands, invalid
moves and roles, all four promotion choices for both colors, check, checkmate,
stalemate, cancelled/confirmed resignation, leave/rejoin, server restart recovery,
and persisted game-over rejection. Fixtures are restricted to rehearsal-owned
catalogs, never production endpoints. All temporary SQL resources were removed.

Reviewed **all 83 production Java files**, including earlier phases, against each
quality category: naming (clear domain names and consistent Java conventions),
decomposition (separate rule/storage/service/transport/session/UI responsibilities,
shared move helpers and square parser), readability (formatting, comments, error
paths, dead code), and package structure (the existing three modules and focused
packages). Cleaned up inline qualified names, duplicate pending-request cleanup,
one redundant position allocation, and an unused private escape constant. No
numeric size limits or predicted rubric deductions were assumed. Maven build
configuration was inspected: coverage is gated in `verify`; Checkstyle and the
public standalone runner are separate checks. The standalone runner packages with
Maven tests skipped, so both it and the full suite were run independently.

The terminal reader preserves partially entered input across a notification but
does not re-echo those characters after redrawing the prompt. This confirmed visual
limitation and normal recovery commands are documented in the pass-off guide.
Current README instructions now describe live gameplay; the old Phase 5 guide is
marked historical. The December 4 deadline remains on the current course schedule.
Next: course grader submission/feedback and TA demonstration; no further planned
implementation milestone remains.

## December 3 sanity audit

Rechecked `main` at `9d59753` against current course instructions and all four
quality categories. No production defect requiring a change was found. This
follow-up commit records fresh verification; the 14 implementation milestones
remain complete, with this audit adding an eighth workday.

### Authoritative source checks

- Course requirements, TA checklist, and quality rubric:
  `fdf99424d3ba4f4322cfbe65102f1a8369c136e9`. Rubric remains 50 automated,
  75 functionality (all-or-nothing), and 30 quality points, with at least
  12 distributed commits as a prerequisite.
- Current starter: `d3ffc6639e2d78d0e88b3fe899936b995d8614e1`. All **23** active
  supplied pass-off Java files match their latest applicable official variants.
  The supplied `UserGameCommand` and `ServerMessage` also match exactly.
- Current public grader: `f9df2ff78d141fcd2b197b8d816b17d605deafe9`. Both
  Phase 6 test/helper files match it byte-for-byte. The downloaded Checkstyle,
  JUnit, and JaCoCo JARs were checked against that revision's Git blob hashes.
- Source comparison details: `/tmp/chess-phase6/dec3-audit/source-check.txt` and
  `all-passoff-source-check.json` in the same directory. Official tests were not
  edited, replaced, disabled, or removed. Student tests remain separate.

### Current checks

| Category | December 3 result | Evidence |
| --- | --- | --- |
| Functional suite | 942 passed; no failures, errors, or skips | `/tmp/chess-phase6/dec3-full` |
| Official public runner | 18/18 WebSocket cases passed independently | `/tmp/chess-phase6/dec3-grader` |
| Quality tool | Course Checkstyle passed on all 83 production files | `/tmp/chess-phase6/dec3-quality.log` |
| SQL coverage | 166/171 lines, 97.08%; 80% gate passed | `dec3-full/jacoco` |
| Facade coverage | 92/92 lines, 100%; 80% gate passed | `dec3-full/client-jacoco` |
| Packaging | Both executable JARs built successfully | `/tmp/chess-phase6/dec3-package.log` |
| Lobby behavior | Authentication, listing, seats, perspectives, observation, outages, persistence passed | `/tmp/chess-phase6/dec3-lobby` |
| Live gameplay | Three clients, commands, invalid actions, promotions, terminal states, departure, and restart recovery passed | `/tmp/chess-phase6/dec3-gameplay` |
| Remote grade / TA | Not run; no awarded grade established | Course grader and TA remain next steps |

The production review included previous phases: all 37 shared, 28 server, and
18 client files. Naming follows domain responsibilities; service, persistence,
protocol, transport, session, input, and rendering responsibilities remain
separated. Shared helpers avoid duplicated move/parsing logic. Formatting,
comments, resource cleanup, dead code, and package organization were reviewed.
No unsupported numeric method-size limit or predicted deduction was used.

The POMs still enforce SQL and facade coverage in Maven `verify`; Checkstyle
and the independent public runner are separate checks. The latter skips Maven
tests during packaging, so it supplements the full-suite run. No source-version,
package-discovery, or coverage warning was found. Java 26 emits a Gson warning
about reflective writes to final chess fields in the standalone runner; this
is a future-runtime compatibility warning, not a test failure or modified-test
warning. Production compilation and the full suite use the required Java 21.

All verification used disposable SQL catalogs; cleanup succeeded and development
data/configuration were preserved. Packaged server logs are clean. The earlier
November 30 terminal visual check remains historical; today's packaged console
checks verified current output and asynchronous input, without repeating that
manual terminal session. No interface changes were made.

Next concrete step: submit the pushed revision to the course grader when
authorized, inspect its actual feedback, and complete the TA demonstration.
Local results support readiness but cannot guarantee a 100% grade.
