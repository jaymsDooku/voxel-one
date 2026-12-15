# Multiplayer save recovery

The command line, protocols, session limits and 60-second autosave period are unchanged. This applies to one server owning one local save directory. Offline saves retain their own publication path.

## Receipt contract

* With a persistent world, a successful explicit save or final save covers the state captured under the server monitor. An accepted bridge load covers the removal, body and original receipt. Settlement publishes the landing once its own save commits. A process crash can lose a reply after commit. Retry a load with the same account, sequence and target. A changed target conflicts. After the 32 most recent receipts per account, the saved sequence high-water mark still prevents replay. The body ID and moving or sleeping state distinguish removal from landing.
* Ordinary edits, inventory changes, city commands and movement are live acknowledgements. Only state included in the save format and captured by a later durable operation survives restart. A denial does not promise persistence. In-memory servers have no durability guarantees.
* Precommit failures fail an explicit save, reject a bridge load or leave a landed pose available for retry. An ambiguous failure forcing the directory after journal rename stops service without a bridge result. Restart determines the outcome. After a durable commit, checkpoint failure leaves the operation successful and recovery pending.

## Order and files

The server captures an independent world and city image together. History collection precedes the city frame. Its mutable buckets are copied and the writer fingerprints the encoded city. One writer handles at most one ordinary capture plus one reserved bridge transaction. Periodic requests skip a busy writer before copying. Explicit callers wait outside the monitor for capacity and their own result. A pending bridge reserves both batches, freezes its physics and withholds the result and body updates. Unrelated commands and ticks can continue. Shutdown blocks further commands, drains the writer and submits a final image. Close waits for writer termination even when interrupted and restores the interrupt flag on return. Concurrent closes wait for that outcome. A failed final save or uncertain commit is reported again on subsequent closes.

The redo journal has one slot. Each commit uses the next generation number and a fresh operation UUID, independent of the voxel edit counter. The writer forces full images in `.after`, `.after.city` and, for cities, `.after.city.history`. It forces a versioned record of lengths and SHA-256 hashes with its own checksum, then atomically renames `.prepare` to `.journal` and syncs the directory. Uncommitted temporary files have no authority. The writer copies, forces and atomically replaces each canonical file, syncs the directory, publishes the matching `.checkpoint` record atomically and syncs again. Journal deletion is synced before reusing any image.

Startup recovers before parsing any world or city. A committed successor replays by replacing full files, with no simulation or command re-execution. An already covered record needs only verification and cleanup. Corruption, sequence gaps and conflicts stop recovery. A world without either record uses legacy loading. Existing world encodings -8/-9/-10 and city encodings 17/18 remain readable.

Keep the entire directory together for backups and restore it while stopped. Reserve all these sibling names, including temporary files. External readers can observe mixed canonical files during publication. Do not edit individual files or run multiple owners. Use a filesystem supporting same-directory atomic replacement, file force and durable directory sync. On Windows the Java provider cannot force directories. Files are still forced and replaced atomically, with process-crash recovery only and no power-loss guarantee there.

## Verification and limits

Run from the repository root with Maven and the project JDK.

```sh
mvn -pl distribution -am -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtest='*Durable*Test,*Recovery*Test,ServerMetricsTest,NetworkBridgeTest,BridgeJournalTest,BrickSessionTest,BaselineTest,CitySavesTest,CityHistory*Test,HistoryProtocolCompatibilityTest' test
```

* DurableStoreTest interrupts before commit, after rename and force, after each file replacement, after manifest publication and after compaction. Two fresh recoveries compare all three files byte-for-byte with the expected generation. Other cases cover a torn prepare, torn commit, changed payload, sequence gap, 100 skipped autosaves and shutdown with an active write.
* NetworkBridgeTest exercises precommit failures, a blocked load and a lost checkpoint after a successful receipt. The last case copies the committed journal before close and retries the same and conflicting IDs after startup. ServerMetricsTest completes an inventory command and a tick while the writer remains blocked.
* CAPTURE work reports copying under the monitor. CHECKPOINT wait reports queue time, and CHECKPOINT work measures encoding and persistence. Copy cost still scales with the live state. Full images cost roughly two writes per byte, plus hashing, forced metadata and space for the previous checkpoint, redo images and a temporary replacement. Each part is capped at 1 GiB and history retains its 64 MiB cap. A stalled disk delays explicit saves, shutdown and conflicting bridge operations.

Tests use temporary directories and deterministic interruptions. They do not simulate physical media failure or establish capacity for thousands of simultaneous players.

### Local Linux sample

The command above passed 49 tests across the reactor with no failures, errors or skips. In one run, two overlapping explicit requests wrote 50,000 and 50,001 distinct edits in order. The second world file was 1,200,060 bytes. Maximum capture time was 4.75 ms and maximum writer queue time after capture was 0.33 ms. Maximum writer work was 146 ms including a deliberate 100 ms stall. These two samples exclude caller time waiting for admission and are not latency percentiles. DurableCityTest also encoded the same captured frame and history before and after another simulated second and compared the files byte for byte.


The interrupted shutdown regression blocked a seed-11 write, interrupted the first close both before and during its wait and started a concurrent retry. Both closes waited until the writer was released. The original save and final save completed, and the first caller retained its interrupt flag. After archiving that generation, a replacement server saved seed 22 at the same path. Fresh recovery retained seed 22. A separate test forced an ambiguous commit after journal rename, checked that both closes failed and recovered the original journal.
