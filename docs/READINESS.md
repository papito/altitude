# Readiness for live use

_What the product is, who uses it and at what scale. What this document covers (security, data safety, operations) and
what it leaves out (the feature set)._

_What "ready for live use" means here, in one or two sentences: what must never happen, and to whom._

## Deployment

_Where and how the product is meant to run, and who can reach it over the network._

- **_Target environment_**: _what it assumes, and which requirements it relaxes or tightens._
- **_Target user_**: _what this user needs that others do not._

_Conflicts between these targets, the ways to resolve them, and the usual choice._

## How to read this

- ✅ marks what holds. `[ ]` marks a gap, followed by its severity: `[CRITICAL]`, `[HIGH]`, `[MEDIUM]` or `[LOW]`.
- `(unconfirmed)` marks a finding that is plausible but that nobody has demonstrated.
- `Fix:` gives the recommended fix first, then the alternatives. `Effort:` is S, M or L.
- _What counts as evidence, and how to cite it so that the reference stays valid._
- _When an item is updated, and what remains of it once it closes._

Each item takes one of these forms:

- ✅ _What holds, in one sentence_ (_the evidence: code, a test, a document_).
- ✅ Accepted exposure: _a known risk that is kept on purpose, and why_.
- [ ] [SEVERITY] _What is missing or wrong, how it can fail, and what the failure costs._ Effort: _S, M or L_.
  - Fix: _the recommended fix, then the alternatives._

## Scorecard

_When the grading was done, at which version, by what method, and what was not graded. When the grades change._

| Grade | Score | Was |
|---|---|---|
| **Ready for live use** (the must-haves) | **_n_ / 10** | _n_ |
| **Engineering quality** of what is built | **_n_ / 10** | _n_ |

_The overall verdict: what is strong, what is missing, and the most serious defects._

| Area at grading | Score | Was | Summary at grading |
|---|---|---|---|
| _Area, linked to its section_ | _n_ | _n_ | _The main strengths, then the main gaps._ |

---

## Must-have

_What has to hold before the first live use. Each section opens with a link to the guide that explains how the area
works, then lists its items._

### Login and sessions

_How credentials are stored and checked, how sessions start, end and expire, how the first account is created, and how a
locked-out administrator gets back in._

### Permissions

_Who may see and change what, where that is enforced, how data is kept apart between owners, and what proves that every
entry point is covered._

### Web security

_Protection against forged requests, script injection, framing and query injection. Security headers, caching, and
which proxy headers are trusted._

### Untrusted input

_Limits on the size, type and complexity of what users send. How it is parsed, how the parsers are isolated, and what
happens when one hangs or crashes._

### Data safety

_How the product avoids losing or corrupting user data._

#### Upgrades of the database

_How the schema changes between versions, what is tested, what is backed up first, and how to go back._

#### External data sources

_What the product reads or changes outside its own storage, and what happens when a source is slow, wrong or
unavailable._

#### Deletion and retention

_What can be undone and for how long, what is deleted for good, and what confirms it._

#### Backups

_What a backup holds and leaves out, how it is scheduled, verified and restored, and how a failed one is noticed._

#### Crashes and drift

_What state a crash, a power cut or a full disk leaves behind, and how mismatches between data stores are found and
repaired._

### Running and upgrading

#### Installing and releases

_The supported platforms, how releases are built, signed and published, and how to upgrade from one to the next._

#### Config, start and stop

_Where configuration comes from, how mistakes in it surface, how secrets are handled, and what a stop finishes or
loses._

#### Queues, memory and locks

_Which background work survives a restart, what can grow without bound, and what can block or deadlock._

#### Errors, logs and health

_What users see when something fails, what the logs record and keep out, and what the health check covers._

#### Load

_The expected load, the limits and timeouts that protect the server, and the measurements behind them._

### User management

_How accounts are added, changed, deactivated and deleted, who may do so, and what happens to the data they own._

### Sharing

_How people without an account get access, how that access is limited, revoked and audited, and what it may expose by
accident._

### Core domain features

_The product's own must-haves, one section for each: what works, what fails, and how a failure looks to the user._

---

## Strongly preferred

_What live use can start without, but should not go without for long._

### Identity and access

_Rate limiting, multi-factor authentication, single sign-on, API tokens and groups._

### Data and content

_Import and export, integrity checks, quotas, supported formats, time zones and the devices the interface supports._

### Operations and hygiene

_Notifications, metrics, crash reporting, telemetry, dependency and supply-chain checks, the security policy and
licences._

---

## Optional / later

_What is out of scope for now, and how well the design leaves room for it._

| Item | Status | Note |
|---|---|---|
| _Feature or capability_ | _Absent, partial, seam exists, blocked or out of scope_ | _What exists to build on, or what stands in the way._ |

## Newer options worth a look

_Recent tools and techniques that could replace or improve a current choice._

| Option | Status |
|---|---|
| _Tool or technique_ | _Whether it is compatible, what it would bring, and what it would cost._ |

---

## Priority order

_The order in which to close the gaps. Entries name items above and leave this list when their items close._

1. **Near-term hardening:** _small fixes that reduce the most risk._
2. **Before real data:** _what protects data that cannot be replaced._
3. **Before outside users:** _what is needed before anyone outside the team gets access._
4. **Later:** _what can wait._
