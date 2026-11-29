# Keep-Music-Playing

> Android 16 / LSPosed audio-focus protection module: keeps the target app playing; lowers the target volume proportionally when other apps play or record; the extreme experimental mode can mute non-target apps.

[简体中文](README.md) | [English](README_en.md)

| Item | Environment |
| --- | --- |
| Android | 16 |
| LSPosed | 2.2.1 |
| libxposed API | 102 |
| Build parameters | `compileSdk 37` / `targetSdk 36` / `minSdk 31` |

| Download / Releases | Link |
| --- | --- |
| LSPosed module page | https://modules.lsposed.org/module/io.github.h1ddenadm1n.keepmusicplaying |
| All versions / Releases | https://github.com/Xposed-Modules-Repo/io.github.h1ddenadm1n.keepmusicplaying/releases |
| Source code | https://github.com/H1DDENADM1N/Keep-Music-Playing |

The module neither creates audio streams nor replaces the player. The target app must be able to launch and play normally on its own.

## 1. Module structure

```mermaid
flowchart LR
    L["LSPosed"] --> A["Target app process hooks"]
    L --> S["system_server hooks"]

    A --> A1["Escalate / lock audio focus"]
    A --> A2["Filter focus-loss notifications"]
    A --> A3["Trigger recovery based on playback state"]

    S --> S1["Handle focus contention"]
    S --> S2["Handle pause / duck / fade"]
    S --> S3["Detect other playback and recording"]
    S --> S4["Adjust target player volume"]
    S --> S5["Extreme experiment: AppOps mute non-target apps"]
```

## 2. Install and enable

```mermaid
flowchart TD
    I1["Install APK"] --> I2["Enable module in LSPosed"]
    I2 --> I3["Scope: System Framework + target app"]
    I3 --> I4["Reboot the phone"]
    I4 --> I5["Select target apps in the module and save"]
    I5 --> I6["Start verification"]
```

| Change | Takes effect |
| --- | --- |
| First install, APK update, change LSPosed scope | Reboot the phone |
| Save policy in the module | system_server refreshes in about 2 seconds |
| Add a new target app | Reboot the phone or restart the target app process |
| "System Framework" not checked | system_server hooks are not loaded |

> "Sync selected apps to LSPosed scope" only files a request; you still have to confirm it in the LSPosed authorization UI.

## 3. Quick configuration

```mermaid
flowchart LR
    Q1["1. Pick only one target app"] --> Q2["2. Coexist mode"]
    Q2 --> Q3["3. Turn off both volume-lowering options"]
    Q3 --> Q4["4. Verify multi-app coexistence"]
    Q4 --> Q5["5. Set playback lowering to 20%"]
    Q5 --> Q6["6. Verify recording, calls, VoIP"]
```

| Step | Setting | Purpose |
| --- | --- | --- |
| 1 | Select only one music app | Reduce the number of variables |
| 2 | Media contention mode: Coexist | First verify basic playback protection |
| 3 | Both volume-lowering options off, level 0% | Rule out volume-change interference |
| 4 | Play the target and another media app together | Verify coexistence |
| 5 | Enable playback lowering, level 20% | Verify contention detection and recovery |
| 6 | Then test recording, calls, VoIP | Verify the remaining policies |

## 4. Configuration overview

| Option | Default | Effect |
| --- | --- | --- |
| Enable module protection | On | Master switch |
| Media contention mode | Coexist | Coexist / Exclusive / Extreme mute |
| Call policy | Calls take priority, auto-resume after | Focus behavior during calls and VoIP |
| Lower target volume when other apps play | Off | Lower target volume while other media plays |
| Lower target volume when other apps record | Off | Lower target volume while other apps record |
| Volume reduction level | 0% | Gain ratio retained by the target player |
| Other protected apps also count as competitors | Off | Whether target apps treat each other as competitors |
| Target app list | Empty | Apps to protect |
| Save configuration | — | Republish configuration to system_server and target apps |
| Sync selected apps to LSPosed scope | — | File a scope request |

## 5. Media contention modes

| Mode | Core mechanism | Other apps | Main side effects | Use case |
| --- | --- | --- | --- | --- |
| Coexist (recommended) | Enable system multi-audio focus; filter ordinary focus loss | Allowed to keep playing | Depends on the vendor ROM's multi-focus implementation | Music, podcasts, video, and games side by side |
| Exclusive protection | Lock target focus; reject other ordinary media focus requests | Focus requests may fail | Changes other apps' normal focus behavior | Target audio must take priority |
| Extreme experiment | Exclusive protection + `PLAY_AUDIO` AppOps mute | Mute non-target UIDs | Strongest intervention; may also mute that app's notification sounds | Other media must be silent while the target plays |

### Extreme mute flow

```mermaid
flowchart TD
    E1["Target app PLAYER_STATE_STARTED"] --> E2{"Other media app present?"}
    E2 -- "No" --> R["Restore AppOps = allow"]
    E2 -- "Yes" --> M["Set PLAY_AUDIO = ignore"]
    M --> E3{"Competitor process still alive?"}
    E3 -- "No" --> R
    E3 -- "Yes" --> W["Keep suppressing other playing apps"]
    W --> E4{"Target stopped / left mode / module off?"}
    E4 -- "No" --> W
    E4 -- "Yes" --> R
```

| Extreme experiment rule | Behavior |
| --- | --- |
| Mute targets | Media / game / unknown-usage playback from non-target, ordinary UIDs |
| AAudio | Supported; does not depend on a player proxy |
| Excluded usages | Alarm, emergency, accessibility, call, ringtone, voice assistant |
| Restore conditions | Target stops, competitor process exits, leave mode, module off |
| Reboot protection | Module clears leftover mute state on startup |
| Detection interval | Checked every second |

> While muted by UID, the competitor's own other audio may also be muted.

## 6. Call policy

| Policy | During call / ringing | After it ends | Risk |
| --- | --- | --- | --- |
| Calls take priority, auto-resume after | Allow the system to pause, duck, or fade the target | Try to re-trigger target playback | Recovery depends on the target app's response |
| VoIP enhancement | Filter ordinary focus loss delivered to the target | Target more likely to keep playing | Not guaranteed to work with every VoIP app |
| Extreme experiment | Ignore ordinary focus loss, try to restore target volume muted by the system | May keep playing | May produce sound alongside the call or behave abnormally |

> Call policy cannot bypass hardware audio routing, the telecom service, or system-level call restrictions.

## 7. Competitor volume lowering

```mermaid
flowchart LR
    P["Other app starts playing"] --> C{"Contention conditions met?"}
    D["Other app starts recording"] --> C
    C -- "Yes" --> A["Lower target gain after ~300 ms"]
    C -- "No" --> R["Restore target gain to 100% after ~1 s"]
```

| Trigger | Conditions required | Does not trigger by default |
| --- | --- | --- |
| Other app playback | Ordinary UID, playback started, media / game / unknown usage | System UID, the target itself, other protected apps |
| Other app recording | An active recording configuration exists in system_server | The target's own recording, system recording, other protected apps |

### Volume conversion

```text
target output gain = 1 - reduction / 100
```

| Reduction | Target retained gain | Listening reference |
| --- | --- | --- |
| 0% | 100% | No reduction; the feature has no effect |
| 20% | 80% | Slight reduction |
| 50% | 50% | About -6 dB |
| 100% | 0% | Target player muted |

| Rule | Description |
| --- | --- |
| Multiple competitors | Applied once, not stacked |
| Restore conditions | Contention disappears, option disabled, level set to 0%, module off |
| Detection interval | Once per second |
| Final volume | Still affected by app-internal volume, system stream volume, and audio path |

## 8. Target apps and configuration sync

| Action | Result |
| --- | --- |
| Check a target app | Added to the protection list and saved |
| Uncheck | Removed from the protection list |
| New target not restarted | App-process hooks not yet installed |
| Added to list only, scope not granted | App-process hooks do not apply |
| Select multiple targets | They may contend with each other; verify one at a time first |
| Click Save configuration | Republish configuration; useful when the LSPosed service has just connected |
| Click Sync scope | Files a request; still needs LSPosed confirmation |
| App list scope | Shows only apps with a launcher entry; no longer requests `QUERY_ALL_PACKAGES` |

## 9. Recommended combinations

| Scenario | Mode | Calls | Playback lowering | Recording lowering | Level |
| --- | --- | --- | --- | --- | --- |
| Music coexisting with other media | Coexist | Calls priority | As needed | Off | 0%–30% |
| Yield target volume while recording | Coexist | Calls priority | Off | On | 50%–80% |
| Other media silent while target plays | Extreme experiment | As needed | As needed | As needed | 0%–100% |
| Multi-target testing | Coexist | Calls priority | As needed | As needed | Start at 0% |

## 10. Verification matrix

| Scenario | Action | Pass criteria |
| --- | --- | --- |
| Coexistence and focus protection | Play the target and another media app together | Both are audible; the target does not stop on ordinary focus loss |
| Playback lowering | Start other media while the target plays | Target lowers after about 1–2 seconds; the other app keeps its volume |
| Playback recovery | Stop the other media | Target recovers after about 1–2 seconds |
| Recording lowering | Start recording while the target plays | Target lowers |
| Recording recovery | Stop recording | Target recovers |
| Extreme mute | Start other media in extreme mode | Other media is silent; the target keeps playing |
| Extreme recovery | Stop the other media or the target | Other media becomes audible again |
| Mode switch | Switch from extreme back to coexist | Other apps are no longer muted |
| Calls / VoIP | Incoming call, hang-up, voice / video call | Follows the selected call policy |

## 11. Log quick reference

```bash
adb logcat -s KMP KMP-App KMP-System
```

| Log / tag | Meaning |
| --- | --- |
| `KMP-App` | Focus and recovery logic in the target app process |
| `KMP-System` | System hooks, contention detection, volume control |
| `Player volume applied` | A new target volume ratio has been issued |
| `Competitor audio muted` | Extreme mode has muted a competitor |
| `Competitor audio restored` | Extreme mode has restored a competitor |

> A successfully issued log does not guarantee an audible change; ultimately rely on real-device listening and AudioFlinger state.

## 12. Build

| Requirement | Value |
| --- | --- |
| JDK | 17 or later |
| Android SDK | 37 |
| targetSdk | 36 |
| Android Gradle Plugin | 9.5.3 |
| Gradle | 9.6.0 (Wrapper) |

| System | Command |
| --- | --- |
| Linux / macOS | `./gradlew :app:assembleRelease :app:lintRelease` |
| Windows | `.\gradlew.bat :app:assembleRelease :app:lintRelease` |

| Build item | Description |
| --- | --- |
| Release artifact | `app/build/outputs/apk/release/app-release.apk` |
| Release signing | Reads the uncommitted `keystore.properties` |
| No signing config | Can still build an unsigned Release, but cannot directly overwrite-install an official build |
| Obfuscation | R8 enabled for Release; keeps `ModuleMain` and libxposed entry points |

> Release keys and passwords must not be committed to the repository; `keystore.properties`, `*.jks`, `*.keystore` are in `.gitignore`.

## 13. Limitations and troubleshooting

```mermaid
flowchart TD
    T1["Feature not working"] --> T2{"Module enabled in LSPosed?"}
    T2 -- "No" --> F1["Enable the module and reboot"]
    T2 -- "Yes" --> T3{"Scope granted for System Framework + target app?"}
    T3 -- "No" --> F2["Check the scope and reboot"]
    T3 -- "Yes" --> T4{"Is the target playing?"}
    T4 -- "No" --> F3["Make the target reach PLAYER_STATE_STARTED first"]
    T4 -- "Yes" --> T5{"Mode, switches, and level correct?"}
    T5 -- "No" --> F4["Fix according to Quick configuration"]
    T5 -- "Yes" --> F5["Check the KMP logs"]
```

| Limitation | Impact |
| --- | --- |
| Depends on Root / LSPosed / Android 16 internal interfaces | Other versions or vendor ROMs are not fully verified |
| Apps may not use standard MediaSession / focus / player interfaces | Cannot guarantee it works for every app |
| App exits on purpose, network drops, DRM fails, process killed | The module is not responsible for recovery |
| Exclusive mode and extreme experiment | Change other apps' focus or audio output |
| Extreme experiment mutes by UID | Competitor's notification sounds, etc. may also be muted |
| Call policy | Cannot bypass the system call audio chain |
| Polling detection | About a 1-second latency |
| Protecting too many apps | Targets may contend with each other |

## 14. Known risks and detection exposure

> This module is not a stealth module: low visibility to ordinary apps, clearly visible to app-list scans / risk control, and behaviorally detectable by the target app and, in extreme mode, by muted competitors.

### 14.1 Observer matrix

| Observer | Can perceive | Main basis |
| --- | --- | --- |
| Ordinary apps without package visibility | Usually cannot discover directly | Cannot see the module package or framework service components |
| Apps with `QUERY_ALL_PACKAGES` | Yes, low difficulty | Package name, permissions, framework service components |
| Security scans / risk control / anti-cheat | Yes, high confidence | Xposed metadata, framework service components, module package |
| The protected target app | Yes, behaviorally | Focus requests, focus loss, and abandon behavior are modified |
| A competitor muted in extreme mode | Yes, directly | Can query its own `PLAY_AUDIO` AppOps status |
| Root / RASP detection | Yes | KernelSU, Zygisk, LSPosed, and the module list itself |

### 14.2 Static fingerprints

| Trace | Current state | Risk |
| --- | --- | --- |
| Package name and launcher entry | `io.github.h1ddenadm1n.keepmusicplaying`, discoverable Launcher Activity | High |
| Framework service components | Inherent components of the libxposed service; recognizable from the app package list | High |
| Xposed metadata | `META-INF/xposed/module.prop`, `scope.list`, `java_init.list` | High |
| libxposed service classes | APK contains `io.github.libxposed.service.*` | High |

> The libxposed service components are an existing part of the upstream framework design. This README does not expand on their implementation or access-control details; refer to upstream security advisories and version updates.

### 14.3 Runtime and behavior

| Trace | Who can see it | Description |
| --- | --- | --- |
| Target process loads module classes | Target app | Detectable via advanced checks such as loaded classes and memory maps |
| Focus request escalation / abandon returns GRANTED | Target app | Can construct behavioral tests to infer hooks |
| Focus loss filtered | Target app | Inconsistent with normal system behavior |
| system_server hooks | Not directly enumerable by ordinary apps | Indirectly perceivable through focus, playback, and mute behavior |
| AppOps mute | Muted app | Can self-check `PLAY_AUDIO=ignore` |
| `KMP` / `KMP-System` logs | root / `READ_LOGS` | Unreadable by ordinary apps |
| `/data/system`, `/data/adb/lspd` state files | root / system | Unreadable by ordinary apps |

### 14.4 Hardening status

| Item | Status | Description |
| --- | --- | --- |
| Signed Release / non-Debug | Implemented | Uses a dedicated release key |
| R8 / obfuscation | Implemented | Keeps LSPosed and service component entry points |
| Minimal package visibility | Implemented | Declares only launcher query |
| libxposed upstream updates | Continuously tracked | Requires regression testing of remote-config compatibility |
| Hiding module package and root app list | External configuration | Can use tools such as FuseHide / HMA-OSS |
| LSPosed scope | User configuration | Grant only necessary apps |
| Extreme AppOps mute | Functional trade-off | Cannot stay hidden from competitors when enabled |

### 14.5 What a competitor can perceive in extreme mode

> A competitor can confirm that it was muted by UID, but behavior alone cannot prove that Keep-Music-Playing caused it.

```text
Target starts playing
    ↓ ≤ 1 s
Competitor PLAY_AUDIO = ignore
    ↓
Competitor can self-check / observe the mute state
    ↓
Target stops / competitor stops / mode exits
    ↓ ≤ 1 s
PLAY_AUDIO = allow
```

| Direct signal | What the competitor can perceive | Reliability |
| --- | --- | --- |
| AppOps self-check | Its own `PLAY_AUDIO` changes from `allow` to `ignore` | Very high |
| AppOps watcher | Receives mute and restore transition callbacks | High, subject to system API limits |
| Focus request | Focus request fails while the target is playing | High, but not unique to muting |
| Actual output | Player continues running while the speaker is silent; confirmable with microphone loopback | Medium |
| Playback state | With sufficient permissions, it may see its own player become inactive or muted | Medium |
| Timing correlation | Transitions align with target or competitor playback with about a 1-second delay | Medium |

| Indirect inference | Can it be confirmed |
| --- | --- |
| Another app holds priority audio focus | Inferable from focus failure, but normal scenarios can produce the same result |
| Its own AppOps mode was changed dynamically | Yes, but AppOps does not reveal who changed it |
| The actor is Keep-Music-Playing | Not from behavior alone; requires package scanning or environment correlation |
| The target app's exact package / UID | Ordinary apps usually cannot see it |

| Not directly observable | Visibility |
| --- | --- |
| `KMP` / `KMP-System` logs | Unreadable by ordinary apps; readable by root, ADB, or `READ_LOGS` |
| `/data/system`, `/data/adb/lspd` state files | Readable only by root / system |
| system_server hooks | Not directly enumerable by ordinary apps |
| Module classes inside the target process | The competitor is outside the target scope and usually cannot see them |

| Question | Answer |
| --- | --- |
| Can it know it was muted? | Yes |
| Can it know when muting starts and ends? | Yes |
| Can it determine this from sound alone? | Not necessarily |
| Can it prove Keep-Music-Playing did it? | Not from behavior alone |
| Can a UID-wide mute remain completely undetectable? | No reliable way; AppOps itself is self-checkable |

## 15. License

| Object | License | File |
| --- | --- | --- |
| This project | Apache-2.0 | [`LICENSE`](LICENSE) |
| libxposed api / service / interface | Apache-2.0 | [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) |
| Gradle Wrapper | Apache-2.0 | [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) |
| Project attribution notice | — | [`NOTICE`](NOTICE) |

The Release APK's `assets/` includes `LICENSE`, `NOTICE`, and `THIRD_PARTY_NOTICES.md`.
