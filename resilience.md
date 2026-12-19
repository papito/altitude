A file indexing system that combines low-level filesystem events with periodic sweeps is a good starting architecture. However, the biggest risk is not necessarily missing a file event. It's **making an incorrect assumption about the state of the filesystem and propagating that assumption into your index.**

This becomes particularly dangerous with NAS mounts, symbolic links, removable drives, network interruptions, and concurrent filesystem operations.

I would design the system around four fundamental principles:

- Filesystem events are hints, not guaranteed facts.
- Inaccessibility is not evidence of deletion.
- Destructive operations should require stronger evidence than constructive operations.
- Every operation should be recoverable, repeatable, and auditable.

# **1. Failure scenarios to protect against**

| Scenario                                     | Potential consequence                                |
| -------------------------------------------- | ---------------------------------------------------- |
| NAS disconnects                              | Entire folder incorrectly marked as deleted          |
| Mount point becomes an empty local directory | Mass deletion from the index                         |
| Symbolic link target changes                 | Wrong filesystem indexed                             |
| Permission changes                           | Existing files treated as missing                    |
| Filesystem event buffer overflows            | Changes silently missed                              |
| Service crashes during a sweep               | Partially reconciled index                           |
| File renamed during a sweep                  | Duplicate or missing records                         |
| File still being written                     | Incomplete content indexed                           |
| Mount points to a different volume           | Existing index incorrectly overwritten               |
| Events arrive out of order                   | Old information overwrites new information           |
| Database becomes unavailable                 | Unprocessed changes lost                             |
| File timestamps are preserved                | Modified content goes undetected                     |
| Ransomware or accidental mass deletion       | Destructive changes propagated throughout the system |
| NAS returns stale cached information         | Incorrect reconciliation                             |
| Multiple indexing workers overlap            | Race conditions and inconsistent records             |

The most concerning failures are the ones that look like successful operations from the application's perspective.

# **2. Never equate missing with deleted**

Consider this scenario:

**NAS connected**

/mnt/documents — 100,000 files

Healthy

**NAS disconnected**

/mnt/documents — empty underlying directory

**Periodic sweep**

Successfully enumerates zero files

&#x20;Unsafe behavior

Delete 100,000 index records.

&#x20;Safe behavior

Mark source unavailable. Preserve all records.

Your system should distinguish between at least these file states:

| State              | Meaning                                                                    |
| ------------------ | -------------------------------------------------------------------------- |
| `PRESENT`          | File verified to exist                                                     |
| `UNVERIFIED`       | Current existence cannot be established                                    |
| `MISSING`          | File not found during a valid observation                                  |
| `DELETION_PENDING` | Sufficient evidence of deletion, awaiting retention or verification policy |
| `DELETED`          | Logically deleted from the active index                                    |
| `PURGED`           | Retained data permanently removed                                          |

An I/O error, timeout, permission error, or disconnected filesystem should never directly trigger deletion.

# **3. Verify filesystem identity, not just the path**

A path is an address, not an identity.

For example, `/mnt/storage/documents` could point to a completely different filesystem tomorrow.

For every watched root, maintain a source fingerprint.

| Property                  | Purpose                                          |
| ------------------------- | ------------------------------------------------ |
| Source ID                 | Internal persistent identifier                   |
| Configured path           | Original user-configured path                    |
| Resolved path             | Actual symbolic link destination                 |
| Filesystem type           | NTFS, NFS, SMB, ext4, etc.                       |
| Volume identifier         | Identifies the underlying volume where supported |
| Mount identifier          | Detects mount lifecycle changes                  |
| Root directory identifier | Detects directory replacement                    |
| Remote server/share       | Identifies network storage                       |
| Last successful scan      | Establishes last known good state                |
| Source generation         | Invalidates work from previous connections       |

On Linux, mount information can be obtained from `/proc/self/mountinfo`. However, mount IDs can be reused, so they should not be treated as permanent identifiers.&#x20;

[image](https://www.google.com/s2/favicons?domain=https://kernel.org\&sz=32)

The Linux Kernel documentation+1



### **Sentinel files**

Another useful technique is placing an identity file inside each managed root, where write access and ownership permit it.

```
/mnt/documents/.indexer-source-id
```

Containing:

```
{
  "sourceId": "eaf7e17b-642b-4f26-90e0-51cf470e13ac",
  "createdAt": "2026-01-01T00:00:00Z"
}
```

Before performing destructive reconciliation, verify that the expected sentinel exists and matches.

A missing or mismatched sentinel should suspend destructive operations. Combine this with other identity checks, since sentinel files can also be copied or deleted.

# **4. Implement a source health state machine**

I would maintain health at the watched-source level, independently of individual files.

| Source state | Add/update    | Delete  |
| ------------ | ------------- | ------- |
| Healthy      | Allowed       | Guarded |
| Suspect      | Verified only | Blocked |
| Offline      | Blocked       | Blocked |
| Quarantined  | Blocked       | Blocked |
| Recovering   | Verified only | Blocked |

A source should not immediately become healthy after reconnecting. It should first validate its identity and complete a successful reconciliation.

Also consider tracking health at the subtree level. One inaccessible directory should not invalidate an otherwise healthy million-file filesystem, but it must prevent deletion of records belonging to that subtree.

# **5. Make sweeps generation-based**

Avoid deleting records incrementally while traversing the filesystem.

Instead, use a mark-and-sweep approach with scan generations.

Suppose your current scan generation is `1042`.

Before reconciliation

| File  | Last seen generation |
| ----- | -------------------- |
| A.pdf | 1041                 |
| B.pdf | 1041                 |
| C.pdf | 1041                 |
| D.pdf | 1041                 |

Scan 1042 completes successfully

| File  | Generation | Result            |
| ----- | ---------- | ----------------- |
| A.pdf | 1042       | Present           |
| B.pdf | 1042       | Present           |
| C.pdf | 1041       | Missing candidate |
| D.pdf | 1042       | Present           |

The sweep process should:

1. Validate source identity and health.
2. Allocate a new scan generation.
3. Record which files were discovered.
4. Record enumeration failures and inaccessible subtrees.
5. Validate the source identity again.
6. Commit the scan's completion status.
7. Identify missing candidates within successfully enumerated scopes.
8. Reconcile concurrent events and revalidate missing candidates.
9. Apply deletion policies.

If the scan crashes halfway through, its incomplete generation must never be used to infer deletions.

Importantly, a successful traversal is not necessarily a consistent point-in-time snapshot. Files can move between directories while you're traversing them. Use filesystem snapshots where available for stronger consistency.

# **6. Introduce a deletion circuit breaker**

This is one of the highest-value safeguards you can implement.

If an unusually large percentage of your index suddenly disappears, stop destructive reconciliation until the situation is understood.

### **Deletion circuit breaker simulator**

Total indexed files

Missing files

Maximum deletion threshold

**5%**

1%

25%

50%

Proposed deletion percentage

# **25.00%**

**Circuit breaker triggered**

25,000 records protected from deletion.

Example starting policies:

| Condition                            | Action                           |
| ------------------------------------ | -------------------------------- |
| More than 5% of files missing        | Pause destructive reconciliation |
| More than 1,000 unexpected deletions | Require additional verification  |
| Entire directory disappears          | Validate parent and source       |
| Entire source appears empty          | Quarantine source                |
| Volume identity changes              | Quarantine source                |
| Sudden mass content modifications    | Suspend version purging          |
| Repeated deletion bursts             | Trigger cumulative rate limit    |

These thresholds are illustrative and should be configurable per source.

Apply the circuit breaker across both the event processing pipeline and periodic sweeps. Otherwise, a large burst of delete events could bypass the sweep's safety mechanisms.

# **7. Use soft deletes and delayed purging**

Never immediately hard-delete a record because a file disappeared.

Maintain tombstones and a recovery window.

1. **Present**

   File exists and is indexed.
2. **Missing**

   File not found during a trustworthy observation.
3. **Deletion pending**

   Independent observations confirm absence.
4. **Soft deleted**

   Hidden from normal search results but data retained.
5. **Retention period**

   For example, 30–90 days of recoverability.
6. **Permanent purge**

   Separate controlled garbage collection process.

If the file reappears, restore its record where identity can be established, rather than unnecessarily creating a new one.

Retain associated metadata, extracted text, thumbnails, embeddings, content hashes, version history, and relationships as appropriate.

The key is to **separate detecting a deletion from permanently destroying data.**

Retention must also respect security, privacy, and applicable data-deletion requirements.

# **8. Treat low-level file events as unreliable**

Every major operating system has limitations in its filesystem notification mechanisms.

| Platform     | Mechanism             | Limitations                                                 |
| ------------ | --------------------- | ----------------------------------------------------------- |
| Linux        | inotify               | Queue overflow, nonrecursive watches, missed remote changes |
| Windows      | ReadDirectoryChangesW | Buffer overflow, network limitations                        |
| macOS        | FSEvents              | Coalesced events, dropped events                            |
| Windows NTFS | USN Journal           | Journal truncation, reset, checkpoint invalidation          |
| NAS          | SMB/NFS               | Protocol-specific notifications and caching behavior        |

Linux inotify does not detect remote changes originating on another machine on a network filesystem. Windows directory notifications can lose buffered events during overflow. macOS explicitly requires rescanning after certain dropped-event conditions.&#x20;

[image](https://www.google.com/s2/favicons?domain=https://man7.org\&sz=32)

Linux manual page+3



### **Prefer reconciliation over direct event mutation**

Instead of implementing this:

```
def on_delete_event(path):    database.delete(path)
```

Implement something like:

```
def on_delete_event(source_id, path):    reconciliation_queue.enqueue(        source_id=source_id,        path=path,        reason="delete_event"    )
```

Then have the reconciliation worker independently determine the file's current state.

This protects you against duplicated events, delayed events, out-of-order events, rename races, and files being recreated immediately after deletion.

When an event buffer overflows, persist a `RESCAN_REQUIRED` flag. Do not clear it until recovery successfully completes.

# **9. Persist events in a durable queue**

An in-memory queue is a potential point of data loss.

A more reliable architecture is:

**Filesystem watcher**

**Periodic sweeper**

**Durable event / work queue**

Persistence · Retry · Replay

**Reconciliation engine**

Stat · Read · Hash · Compare

**Safety and validation layer**

Identity · Health · Circuit breaker

**Authoritative metadata store**

Transactions · Versions · Tombstones

**Search index**

**Recovery storage**

Techniques worth implementing include at-least-once processing, idempotent consumers, durable checkpoints, exponential retries, dead-letter queues, transactional outbox patterns, and replayable work records.

Only acknowledge a work item after its required durable state has been committed.

A durable queue protects events that your application has received. It cannot recover events that the operating system never delivered, which is why sweeps remain essential.

# **10. Protect against file and directory identity problems**

Paths alone are insufficient to identify files.

Consider:

```
report.pdf → renamed to archive.pdf
```

Versus:

```
report.pdf → deleted
archive.pdf → newly created
```

The resulting directory listing could look identical.

Maintain multiple identity signals where available.

| Signal                     | Use                                   |
| -------------------------- | ------------------------------------- |
| Internal document ID       | Persistent application identity       |
| Filesystem file ID / inode | Detecting renames within a filesystem |
| Volume ID                  | Scoping filesystem identifiers        |
| Relative path              | Current logical location              |
| Content hash               | Detecting identical content           |
| File size                  | Cheap change detection                |
| Modification timestamp     | Cheap change detection                |
| Source generation          | Rejecting stale observations          |

Inodes can be reused, network file IDs can behave differently after reconnection, and identical hashes do not necessarily mean two files are the same logical document.

### **Symbolic links and hard links**

Pay particular attention to symbolic link cycles, dangling links, junctions, bind mounts, overlapping watched roots, and multiple paths referencing the same physical file.

Explicitly define whether your system indexes the link, the target, or both. Track visited directory identities during recursive traversal to prevent loops.

# **11. Protect against files being modified while indexed**

A file creation event does not mean the file has finished being written.

For example, a 10 GB file being copied to a NAS could be visible long before its contents are complete.

A safer indexing procedure is:

```
with open_file(path) as file:    before = fstat(file)    content = read_and_extract(file)    after = fstat(file)    if fingerprint(before) != fingerprint(after):        schedule_retry(path)        return    if not path_still_references(path, file):        schedule_retry(path)        return    commit_new_version(content)
```

Additional safeguards include debouncing, checking file-size stability, using close-write notifications where supported, validating extracted content, computing hashes, and retrying failed extractions.

These checks are useful heuristics, not absolute guarantees of content consistency. Snapshots or coordination with writers provide stronger guarantees.

**Never replace the last successfully indexed version with an unsuccessful extraction.**

If extraction fails, retain the previous version and mark it stale or pending reindexing, subject to access-control requirements.

# **12. Handle concurrency between sweeps and events**

Consider this race condition:

Result: An existing file is removed from the index by an outdated observation.

Protect against this using optimistic concurrency control, per-file revisions, compare-and-swap operations, source generation tokens, and fencing tokens for distributed workers.

For example:

```
UPDATE files
SET status = 'DELETION_PENDING',
    revision = revision + 1
WHERE id = :file_id
  AND revision = :observed_revision
  AND source_generation = :observed_source_generation;
```

If another worker has modified the record since the original observation, the operation fails and reconciliation must be retried.

Also revalidate the filesystem observation before committing destructive changes.

# **13. NAS-specific protections**

I would treat network filesystems as a separate reliability class.

| Risk                          | Mitigation                                |
| ----------------------------- | ----------------------------------------- |
| Network disconnect            | Suspend destructive operations            |
| Stale file handles            | Reopen handles and validate source        |
| Silent mount replacement      | Verify source fingerprint                 |
| Cached directory listings     | Repeated or server-side verification      |
| Server failover               | Revalidate identity and reconcile         |
| Remote changes not notified   | Independent polling                       |
| Authentication expiration     | Mark unavailable, not deleted             |
| Blocking filesystem calls     | Isolated workers and timeouts             |
| Slow enumeration              | Adaptive scanning and backpressure        |
| Server restored from snapshot | Detect unusual mass changes               |
| Permission-filtered listings  | Verify access scope before reconciliation |

NFS clients can cache both positive and negative directory lookups, meaning a file that exists remotely may temporarily appear absent to the client.&#x20;

[image](https://www.google.com/s2/favicons?domain=https://manpages.debian.org\&sz=32)

Debian Manpages+1



Where possible, run a lightweight indexing agent directly on the NAS or storage server. Alternatively, use a storage provider's change journal, snapshot API, or native notification mechanism.

This reduces dependence on client-side filesystem observations.

Isolate network filesystem workers from local filesystem workers so a hung NAS doesn't bring your entire indexing service to a halt.

# **14. Separate the index from the authoritative data**

Ideally, the search index is a disposable, rebuildable projection of your authoritative metadata.

| Storage layer         | Responsibility                         |
| --------------------- | -------------------------------------- |
| Source filesystem     | Original file content                  |
| Metadata database     | Identity, state, relationships         |
| Durable queue         | Pending changes                        |
| Content/version store | Recoverable content and extracted data |
| Search index          | Searchable representation              |
| Audit log             | History of decisions and mutations     |
| Backup storage        | Disaster recovery                      |

If you're using Elasticsearch, OpenSearch, Lucene, or a similar search engine, consider rebuilding into a new index and atomically switching the active index or alias once the rebuild has been validated.

Avoid deleting the existing index before its replacement is ready.

For actual source files, run the indexer under a read-only identity whenever possible. It should not have permission to delete or modify original documents unless that is an explicit product requirement.

**An index is not a backup.** If a file is created and deleted between sweeps and its notification is missed, the indexer may never know it existed. Recovering original content requires snapshots, versioned storage, or independent backups.

# **15. Monitor for silent failures**

Some of the most damaging problems occur without exceptions or service crashes.

Track metrics such as:

| Metric                              | What it detects           |
| ----------------------------------- | ------------------------- |
| Last successful scan per source     | Stale index               |
| Last successful full reconciliation | Incomplete coverage       |
| Event queue depth                   | Processing bottlenecks    |
| Oldest unprocessed event            | Indexing delays           |
| Dropped event count                 | Missed changes            |
| Watch registration failures         | Unmonitored directories   |
| Indexed file count                  | Unexpected disappearance  |
| Pending deletion count              | Destructive anomalies     |
| Source identity changes             | Mount replacement         |
| Scan error rate                     | Unreliable enumeration    |
| Extraction failure rate             | Content indexing problems |
| Event vs. sweep discrepancies       | Watcher reliability       |
| Last verified backup                | Recovery readiness        |

Maintain an append-only audit log explaining why every deletion was proposed, approved, and executed.

# **16. Perform chaos and fault-injection testing**

I would make these scenarios part of your automated integration testing.

### **Data-loss prevention test checklist**

0/18

Disconnect NAS during a sweep

Unmount NAS leaving an empty directory

Mount a different volume at the same path

Change a symbolic link target mid-scan

Remove permissions from a populated directory

Terminate the service halfway through reconciliation

Overflow the filesystem event buffer

Drop, duplicate and reorder events

Rename a directory containing thousands of files

Create and delete a file while a sweep is running

Modify a large file during extraction

Disconnect the metadata database

Run two reconciliation workers concurrently

Simulate disk-full errors

Simulate mass deletion or ransomware-like changes

Restore NAS from an older snapshot

Reintroduce a previously deleted file

Restore the metadata database and rebuild the index

&#x20;Copy checklist

The test invariant should be that infrastructure failures never cause irreversible deletion of valid indexed data, and that the index eventually converges to the actual filesystem state once the source becomes stable and accessible.

# **17. Recommended implementation priorities**

If I were hardening your existing system, this is the order I would prioritize the work.

| Priority | Feature                                           | Impact    |
| -------- | ------------------------------------------------- | --------- |
| P0       | Read-only access to source files                  | Critical  |
| P0       | Source health and mount identity validation       | Critical  |
| P0       | Deletion circuit breaker                          | Critical  |
| P0       | Soft deletes and tombstones                       | Critical  |
| P0       | Successful-scan requirement for absence detection | Critical  |
| P1       | Durable event queue                               | Very high |
| P1       | Idempotent reconciliation                         | Very high |
| P1       | Generation-based sweeps                           | Very high |
| P1       | Event overflow recovery                           | Very high |
| P1       | Concurrency control and fencing                   | Very high |
| P1       | Independent backups and restore testing           | Very high |
| P2       | Content hashing and versioning                    | High      |
| P2       | Subtree-level health tracking                     | High      |
| P2       | Anomaly detection                                 | High      |
| P2       | Native NAS integrations                           | High      |
| P2       | Comprehensive fault-injection testing             | High      |

I've assumed your system is primarily a read-only indexer, rather than a bidirectional file synchronization system. I've also kept the design platform-independent because the underlying operating system, database, and storage protocols weren't specified. The example thresholds and retention periods are starting points, not universal defaults.

# **The overarching design principle**

I would implement an **asymmetric trust model** for filesystem observations.

| Observation               | Required confidence    |
| ------------------------- | ---------------------- |
| Adding a file             | Moderate               |
| Updating metadata         | Moderate               |
| Replacing indexed content | High                   |
| Marking a file missing    | High                   |
| Deleting a document       | Very high              |
| Permanently purging data  | Extremely high         |
| Deleting an entire source | Explicit authorization |

When the system is uncertain, preserve the last known good data while clearly marking it as stale or unverified. Independently enforce current access permissions so retained content does not become an unauthorized disclosure.

I'd much rather have an index that temporarily retains a missing file than one that permanently loses 100,000 records because a network cable was unplugged.