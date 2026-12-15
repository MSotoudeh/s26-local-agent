# Device management: capabilities, package state and verified outcomes

This is a client-side operational runbook for an authorized Samsung Galaxy
device, not a new Android-agent feature or a claim that the connector exposes
every operation described here. The reusable ChatGPT client skill
`s26-ultra-device-management` follows this workflow. Its installation,
availability and version must be checked separately from the APK and the
on-device local skill registry.

## 1. Discover the live capabilities

At the start of a device task, discover the currently connected device,
Android/One UI build, runtime readiness, supported tool actions and grants.
Read the live action schemas instead of assuming that an older connector
schema or a previously available backend still applies.

Distinguish app identity, shell identity, and root access. Record the actual
execution identity, not merely the requested one. Do not treat Shizuku as
root, assume that a privileged action is supported, or request broader
privilege to defeat a restriction.

Use the least-privileged supported operation that satisfies the request:
public Android APIs or a connector's explicit device action, followed by
other documented and authorized paths where appropriate. Prefer read-only
observations before changes. A policy denial or access restriction is a
stop condition for that path, not permission to circumvent it.

## 2. Establish the target and baseline

Resolve the intended device and exact package identifier. Enumerate Android
users and managed profiles; do not assume profile IDs, or equate "Work"
with the current foreground user. Treat the owner's personal profile,
managed profile and other containers as separate targets. If a target is
absent from the selected profile, report a verified no-op.

For a package audit, collect:

| Evidence | Meaning |
|---|---|
| Installed packages for each selected user | Effective per-user installed state |
| Disabled packages for each selected user | Distinguishes disabled from absent |
| Known system packages, including uninstalled ones | A firmware package can remain available without being installed for a user |
| System versus non-system classification | Helps distinguish per-user removal from deletion of an ordinary app |
| Package metadata, code path and installer where accessible | Provides provenance, not conclusive proof of who performed a later action |
| Build, observation time, and exact target user | Makes snapshots comparable |

Preserve full package identifiers and stable report IDs. For large inventories,
check command completion, truncation and count consistency. Use the union of
package identifiers across selected profiles for a combined table; do not add
the per-profile counts and call the result unique packages.

A possible read-only shell observation is:

```sh
pm list users
pm list packages --user USER_ID
pm list packages -d --user USER_ID
pm list packages -s --user USER_ID
pm list packages -u -s --user USER_ID
getprop ro.build.version.incremental
```

Replace `USER_ID` with an observed, authorized profile identifier. Use exact
package matches when validating a single target. An installed listing alone
does not show that an app is running; an empty result from a failed command
does not establish absence.

## 3. Assess packages before a change

Consult the current [UAD-NG package catalog][uad] and its [change history][uad-history]
as advisory evidence. Record the catalog revision, recommendation, available
description and declared dependencies. Missing entries or empty dependency
lists are not evidence of safety. UAD recommendations are not verified
against every firmware, profile or user configuration.

Assess independently:

- functional impact (feature loss, dependencies, local data and active roles);
- removal semantics (per-user removal, disabling, ordinary app uninstall);
- persistence risk (firmware, OEM/store provisioning, backup and feature downloads);
- evidence quality (observed, documented, inferred or unknown).

Preserve core system, security, update, networking, telephony and profile
management components unless a supported, appropriately authorized procedure
specifically establishes safe handling. A managed-profile action must respect
its owner and policy boundary. Retain Knox/container-related components
when their dependencies are unresolved. Do not equate a privacy or battery
claim with evidence that removal is safe. Treat an unknown component as
unresolved rather than inventing a function.

Present a decision-ready table with stable IDs, exact package, state in each
profile, UAD category, consequence, recommended disposition and return risk.
Only act on the precise package/profile combinations the owner authorized.
Do not silently substitute disabling for uninstalling, broaden the action to
related packages, or touch another profile.

## 4. Execute and attribute failures

Capture the exact supported operation, target, requested and actual identity,
result/error, and independent postcondition. A transport success or shell
exit code is not proof of package removal: inspect the per-item operation
result and live package state.

A failed command proves that the attempted route did not complete as intended.
It does not establish that the overall device capability is unavailable.
Conversely, an apparent success elsewhere does not authorize reproducing an
unverified route. Check the connector's documented actions, actual grants,
and the device's security restrictions; only consider supported alternatives
that operate within the same authorization and policy boundaries. Stop on
an unresolved permission or policy restriction. Do not use hidden interfaces
or privilege changes to evade enforcement.

### Observed Android 17 lesson (sanitized, 2026-12-15)

During an authorized package-management session, a standard shell uninstall
request for two optional Bixby system components returned an error requiring
root for per-user system-app deletion. A subsequent read-only check showed
both packages absent from the requested user; Package Manager logs attributed
the successful operations to shell UID 2000, rather than root.

The exact successful client/API route was not established. The evidence
therefore supports a route-specific failure and a separately observed effect,
not a documented replacement method, a general Android 17 rule, or proof
that all system packages can be removed with shell. Firmware copies remained
known to Package Manager. No alternative deletion technique has been added
to this runbook.

This is consistent with the distinction between an execution receipt and
the verified effect described in [Smart Fallback](smart-fallback.md).
The correct response to incomplete evidence is to state the limitation,
not infer a privileged capability or retry a destructive action blindly.

## 5. Verify the effect independently

Use fresh, successful read-only queries after each authorized change.
Distinguish these outcomes:

| Observed state | Report |
|---|---|
| Package still installed, disabled | Disabled only |
| Package absent for target user, still known as a system package | Uninstalled for that user; firmware copy may remain |
| Ordinary package absent across all relevant users and no current package/APK record | Ordinary uninstall verified at Package Manager level |
| Package remains installed | Removal not verified; report the operation error or discrepancy |
| Connection or observations incomplete | Unknown; do not report success or unchanged state |

An ordinary uninstall does not prove that no physical bytes remain on
storage, that no user data remains elsewhere, or that the app cannot be
downloaded again. For system apps, a retained factory package record and an
updated package record can coexist; distinguish effective per-user state
from historical/factory records. Confirm that non-target profiles and
unrelated packages were not changed to the extent the baseline supports.
Count changes alone cannot prove identical membership.

## 6. Observe OEM return without changing device state

A persistence baseline records the build, snapshot timestamp, profile
identifiers, installed/disabled sets and relevant package provenance.
Keep live inventories and user-specific identifiers in private owner-approved
storage, not this public repository.

For a later valid snapshot with the same scope, compute separately:

- **returned:** previously absent, now installed for the target user;
- **re-enabled:** previously disabled, still installed, now not disabled;
- **removed:** previously installed, now absent;
- **newly disabled:** previously installed and not disabled, now disabled;
- **build changed:** firmware differs from the preceding valid snapshot.

Report only new transitions compared with the last successful observation.
Do not confuse firmware-known packages with installed packages, or assume a
state transition was caused by the OEM. Check available installation-source
metadata and logs for attribution; if attribution is unavailable, state that
explicitly. A failed or incomplete snapshot must not overwrite the last valid
one. Monitoring is read-only unless the user separately authorizes a specific
change; never automatically remove or disable a returned package.

Do not promise non-return after reboot, OTA, factory reset, restore or store
installation without corresponding evidence. Do not disable updates,
security controls or device-management mechanisms to prevent return.

## 7. Handoff and maintenance

Record what was observed, what changed, what failed, what was not tested,
and what remains uncertain. Use [the experiment protocol](experiment-protocol.md)
for new acceptance evidence. Update a reusable route only after verified
success, with device/runtime/version scope and invalidation conditions.
Do not claim the client skill is installed or the APK has changed merely
because documentation or a skill archive was created.

[uad]: https://github.com/Universal-Debloater-Alliance/universal-android-debloater-next-generation/blob/main/resources/assets/uad_lists.json
[uad-history]: https://github.com/Universal-Debloater-Alliance/universal-android-debloater-next-generation/commits/main/resources/assets/uad_lists.json
