# MolliKey specification

This specification consolidates the project's design notes (configuration data model, object relationships, symbols and direction, styling, layers) and its design decisions. Requirement IDs appear in brackets. Identifiers such as D17 in code comments refer to the project's design-decision log, which is not part of this repository. Current-model reconciliation: 3 November 2026.

## 1. Principles

- **[CORE-001]** Behavior comes only from configuration interpreted by generic code. No code path may branch on an object's ID, name or label.
- **[CORE-002]** Execution: input → Button → InteractionBinding → Effect → result. Structure: Keyboard → Group → Placement → Button.
- **[REL-001]** Define once, reference many times, override only what differs. Overrides are sparse. Variant depth is 1.
- **[CORE-003]** Presentation, style, layout and behavior are independent.
- **[RUN-001]** Configuration and runtime state are separate. Runtime state is never persisted into configuration.

## 2. Core model

A **Workspace** holds collections keyed by ID: `keyboards`, `groups`, `groupVariants`, `layouts`, `buttons`, `effects`, `states`, `assets`, `feedbackProfiles`, `styleProfiles`, `themes`, `payloads`, `deliveryPolicies`, `languageProfiles`, `writingSystems`. It also has `schemaVersion` (currently **3**), `builtInVersion`, `editedBuiltIns[]` (`KIND:id`), installed `packs[]`, and sparse `app` settings. Built-in refresh preserves edited objects (D57). App settings belong to the person and are omitted from single-keyboard exports and packs (D62).

An omitted workspace version is read as schema 1. Schemas 1 and 2 run the historical state-variant conversion before upgrading to schema 3. If the bounded conversion leaves legacy conflicts, the app reports that the configuration needs repair and preserves the original file. Schema 3 preserves independently authored state-variant style properties and skips that historical conversion. An automatic draft upgrade keeps Undo and Redo and writes only if the resulting draft fits the read limits.

| Object | Fields (`?` = optional) |
|---|---|
| AppSettings | `keyHeightDp?, keySpacingDp?, keyPreview?, autoCapitalize?, feedback?, interaction?`. Unset preview/capitals mean **on** (D77); explicit off is preserved. |
| Keyboard | `id, name?, groupIds[] (≥1, ordered set; first is initial), stateIds[], languageProfileId?, feedbackProfileId?, themeId?, styleOverride?, interaction?, toolbarGroupId?, keyHeightDp?, barSteady=false` |
| Layout | `id, rows ≥1, columns ≥1, horizontalGap?, verticalGap?, padding (dp), horizontalDirection: LTR/RTL, columnScale=1, keyWidthUnit?`. Unset gaps follow app spacing, then 4 dp across / 6 dp down (D65). Subdivision is 1, 2 or 4; rows are at most 30 and columns at most `30 × columnScale`. Ordinary new-key width is `keyWidthUnit` current columns, or `columnScale` if unset (D95). This authoring reference changes no saved positions by itself; refinement scales an explicit reference with the placements. |
| Group | `id, name?, layoutId, placements[] (≥1), feedbackProfileId?, feedbackOverride?, styleProfileId?, styleOverride?, interaction?, keyHeightDp?, rowAlignments{row:LEFT/CENTRE/RIGHT}`. Absent policies leave positions free. |
| GroupVariant | `id, name?, baseGroupId, overrides[]`. Each override is `{buttonId, replaceWithButtonId}` or `{buttonId, trigger, effectId}` |
| Placement | `buttonId, row, column, rowSpan=1, columnSpan=1` |
| Button | `id, name?, presentation {text?, iconAssetId?, imageAssetId?, contentDescription?, symbol?}, bindings[] {trigger, effectId}, stateVariants[] {when{stateId,value}, andWhen[]?, presentation?, bindings?, styleOverride?}, feedbackProfileId?, feedbackOverride?, styleProfileId?, styleOverride?, interaction?, barWhen[]?`. Variant conditions are a conjunction (D35); bar moments apply only in contextual toolbars, not steady bars (D72). |
| Effect | `id`, then one of the types in §8 |
| State | `id, values[] (≥2), initial, lifetime: STICKY/ONE_SHOT, resetValue?, sentenceStartValue?` |
| Asset | `id, name?, type: IMAGE/AUDIO/ICON, mimeType, path` (content-addressed file within the workspace store) |
| FeedbackProfile | `id, name?, haptic?: Bool, hapticStrength?: LIGHT/MEDIUM/STRONG, sound?: Bool, soundAssetId?: AUDIO asset, systemClick?: Bool, speak?: Bool, spokenSource?: DESCRIPTION/LABEL/CUSTOM_TEXT, speakText?: String, pressHighlight?: Bool` (all optional → sparse; `systemClick=true` and an asset are mutually exclusive) |
| StyleProfile | `id, name?` plus `normal: StyleProperties {background?, foreground?, fontSizeSp?, fontWeight?, cornerRadiusDp?, borderWidthDp?, borderColor?, paddingDp?}` and variants `pressed?, selected?, disabled?` (each a StyleProperties) |
| Theme | `id, name?, keyboardStyleId?, groupStyleId?, buttonStyleId?, popupStyleId?, candidateStyleId?` |
| CommunicationPayload | `id, text?, imageAssetId?, audioAssetId?, deliveryPolicyId?` |
| DeliveryPolicy | `id, playAudio, speakText, commitText, commitImage, commitAudio, textIfMediaRefused` (Booleans). Media fallback is explicitly authored (D44). |
| LanguageProfile | `id, name?, language (BCP-47), writingSystemIds[], inputMethod: DIRECT/PINYIN/ROMAJI_KANA/HANGUL_2SET/RULES, rules[] {from,to}` |
| WritingSystem | `id, name?, script, textDirection: LTR/RTL/AUTO` |
| InstalledPack | `id, name, version, licence, attribution?, description?, objects[] (KIND:id), wordLanguages[], lexicons[], payloadDigest?`. The optional digest selects an immutable payload; absent uses legacy storage. Retain payloads reachable from draft, activation, Undo or Redo; stage writes before publishing installation (D69). |
| InteractionTiming | `longPressMs?, doubleTapMs?, swipeMinDp?, touchSlopDp?, repeatInitialDelayMs?, repeatIntervalMs?` (sparse at app, keyboard, group and key levels) |

Colors are `#RRGGBB` or `#AARRGGBB`.

Row alignment is an optional **authoring policy**, applied after a successful placement/grid/policy edit, before publishing the one undoable saved change. Labels, feedback and app settings do not reflow retained groups. Directions are physical even in RTL. Single-row keys pack in their existing order inside free intervals; tall keys are fixed obstacles. Exact half-cell centres can refine the shared grid: columns and every user's horizontal coordinates/spans scale together, preserving pixels, gaps, padding and popup width. Integer placement APIs remain integer APIs; D68's readout uses whole editing units with the usual key width. Refined Add targets join adjacent subdivisions into full original-unit slots. At the bounded quarter-cell limit, an unrepresentable exact centre is refused without saving; already-valid imported geometry is preserved. This does not yet provide every half-step authoring control or the corresponding old-grid Add journey (see HISTORY_AUDIT).

## 3. Identity and reuse

- **[REL-002]** IDs follow D9. They are unique within each kind. Every reference must resolve to an object of the right kind.
- **[REL-003]** `Keyboard.groupIds` is an ordered set: the same Group or variant may not appear twice. A Group may be shared by many keyboards.
- **[REL-004]** The same Button may appear in many placements, including twice in one Group.
- **[REL-005]** A GroupVariant resolves to its base Group with its overrides applied. The base is never mutated.
  - `replaceWithButtonId` swaps the Button in every placement of `buttonId`.
  - A binding override produces a derived Button, compiled with a synthesized ID `buttonId@variantId`, whose binding for that trigger uses the given Effect.
  - A variant's base must be a Group, not another variant.
- **[REL-006]** Duplicate detection *suggests* reuse for structurally identical Buttons, Layouts and Groups (identical apart from ID and name). It never merges them.
- **[REL-007]** Where-used queries answer: the keyboards using a Group, the placements of a Button, and the Buttons using a StyleProfile.

## 4. Language

- **[LANG-001]** A Keyboard's LanguageProfile selects an InputMethod. Without one, the keyboard uses DIRECT.
- **[LANG-002]** `CommitText` bypasses token interpretation. If a composition is in progress, the method may consume the text as a separator to confirm its highlighted candidate. Pinyin and Romaji use Space to confirm. Otherwise one editor commit contains the finished composition followed by the literal text. `SendInputToken` feeds the active method. DIRECT commits tokens immediately. When the editor port refuses a commit, keep the previous pending composition, candidates and one-shot values for retry. A dependent command waits for the flush to succeed. Each independent delivery step still follows its own policy.
- **[LANG-003]** An input method is a pure state machine: `onToken`, `onBackspace`, `onSelectCandidate(i)`, `finish()`. It returns a composing text, a CandidateSet and committed text.
  - **Pinyin:** tokens are Latin letters. The candidate list comes from the lexicon. Selecting a candidate commits its text and keeps any remaining syllables.
  - **Romaji:** converts tokens to kana deterministically. `nn` and `n` + consonant give ん, and a doubled consonant gives っ. A shift-state token set can produce katakana via `SetInputMethod`. There is no Kanji conversion.
  - **Hangul 2-set:** composes jamo into syllables, including splitting a final consonant onto the next syllable.
- **[LANG-004]** Text is handled as strings. DeleteBackward removes one extended grapheme cluster using pinned Unicode 17.0.0 rules and metadata (D96), independent of the Android/JDK Unicode version. If bounded editor context cannot establish a whole boundary, leave the text intact; explicit selection remains deletable.
- **[LANG-005]** No manual shaping or bidirectional reordering. Candidate-bar direction follows the first WritingSystem's textDirection. Key order follows Layout.horizontalDirection.
- **[LANG-006]** The same Group can serve several LanguageProfiles, because its Buttons send tokens.

## 5. Interaction layer

- **[INT-001]** Triggers: `TAP`, `LONG_PRESS`, `DOUBLE_TAP`, `REPEAT`, the four `SWIPE_*` directions and the four `DRAG_STEP_*` directions.
  - `TAP` fires on release.
  - `LONG_PRESS` fires once, after its threshold.
  - `REPEAT` fires after an initial delay and then at an interval while the key is held. It stops immediately on release or cancel, and a release after repeating began fires no `TAP`. Finger movement does not stop it.
  - Each `DRAG_STEP_*` binding has its own effect and optional `stepDistanceDp`. It defaults to 12 dp and accepts values from 1 to 400 dp (VAL-033). A state or group override can specify a new distance or inherit the base binding's distance.
- **[INT-002]** Gesture recognition depends on down, move, up and cancel samples (with timestamps and positions) and clock ticks. A late tick never produces a burst of timed repeats. A movement sample can cross multiple drag steps.
- **[INT-003]** Interaction timing is sparse and cascades per field, like style and feedback: built-in defaults → App `interaction` → Keyboard `interaction` → Group `interaction` → Button `interaction`. The resolved timing is compiled into every key, and `explain` reports which level supplied each value (`interaction.*`).
  - Defaults: `longPressMs=450, doubleTapMs=250, swipeMinDp=40, touchSlopDp=8, repeatInitialDelayMs=400, repeatIntervalMs=60`.
  - VAL-012 bounds apply at every layer, including the app: long press 150–3000 ms, double tap 0–1000 ms, swipe 5–400 dp, slop 1–100 dp, repeat delay 100–2000 ms and interval 20–1000 ms. Invalid values are rejected without saving.
  - An ordinary Backspace therefore needs only `REPEAT → DeleteBackward`.
- **[INT-004]** The target key is the one under the **down** event.
  - The first completed bound drag step locks the gesture to its dominant axis. Every full distance crossed on that axis fires the bound direction once, including when moving back across the last completed step. Fractional distance carries to the next sample. A direction can have its own distance. A final release sample can cross an additional threshold.
  - A claimed drag suppresses tap, swipe, long press and timed repeat for that touch. A long press or timed repeat that has already fired keeps the gesture. Cancellation or replacement of the captured editor or keyboard session stops dispatch. The visible key editor exposes drag directions under More interactions and a screen reader can invoke an active direction one step at a time.
  - Process a delivered movement batch in sample-time order. A short movement inside the hold slop at or after an eligible hold deadline is a hold if no gesture has claimed the touch. A hold already delivered to the editor stays delivered when a movement batch arrives later. When no drag step is reached on release, the usual swipe and outside-target checks still apply.
  - A drag on a popup key keeps the captured popup available during the gesture and dismisses that popup after a delivered action when the touch ends. A toolbar key with a stepped binding captures movement from its chip, including diagonal movement. Other chips retain normal strip scrolling, and an overflowing toolbar with stepped keys provides a paging control.
  - If finishing an overlapping touch changes the group or popup, a second down on the outgoing grid is discarded until the current group and popup have touch targets.
  - Movement beyond `swipeMinDp` gives a swipe in the dominant axis, if the key binds that swipe. Otherwise, a release outside the same expanded touch target used on press cancels the gesture; a stationary gap/padding press commits its target (D69).
  - `LONG_PRESS` fires only if bound, and only if the finger stayed within the touch slop.
  - `DOUBLE_TAP` is recognized only if bound. The first tap still fires `TAP` immediately, and a second tap within `doubleTapMs` fires `DOUBLE_TAP`. No trigger ever delays a `TAP` that its key does not need.
  - `LONG_PRESS` and `REPEAT` both act on a held key, so one face of a key may bind only one of them (VAL-022).
- **[INT-005]** While a popup is open after a long-press:
  - sliding onto one of its keys and releasing activates that key's `TAP`;
  - releasing on the anchor keeps the popup open for tapping, even when a popup too tall to fit above or below has to overlap its anchor: the anchor wins over any popup key under the finger;
  - releasing elsewhere closes it.

  A popup never covers its anchor.
- **[INT-006]** Overlapping touches roll over: a new finger completes the previous finger's gesture (as a release where that finger is now) and starts its own.
- **[INT-007]** Feedback, from the resolved profile, runs on the down event. `LONG_PRESS` adds a long-press haptic.

## 6. Runtime state

- **[RUN-002]** Runtime state holds:
  - the active keyboard ID;
  - the active Group ID;
  - the open popup Group ID and its anchor Button;
  - state values by ID;
  - the active input method with its composition;
  - the current CandidateSet and the highlighted candidate. The list is continuous and scrolls, so there are no pages. The highlight returns to the first candidate whenever the composition or its candidates change;
  - the pressed Button.
- **[RUN-003]** Initial values come from configuration. They reset when a keyboard is (re)activated or the editor session starts. Nothing in runtime state is written back to configuration.
- **[RUN-004]** A ONE_SHOT reset follows D11.
- **[RUN-005]** The edits made by one key action or candidate selection are grouped (EditorPort `beginBatch`/`endBatch`), so the host editor observes only the final state.

## 7. Validation (rule IDs appear in author messages)

Severity: **E** error (blocks activation), **W** warning, **S** suggestion.

| Rule | Sev | Predicate |
|---|---|---|
| VAL-001 | E | ID syntax violates D9 |
| VAL-002 | E | Unresolved reference (any field ending `Id`/`Ids`, bindings, placements, overrides) or reference to the wrong kind |
| VAL-003 | E | Keyboard has no Groups, or a Group appears twice in `groupIds` |
| VAL-004 | E | Group has no placements |
| VAL-005 | E | Placement outside its Layout's bounds, or span < 1 |
| VAL-006 | E | Two placements in one Group overlap |
| VAL-007 | E | State has fewer than 2 values, or `initial`/`resetValue` is not in `values` |
| VAL-008 | E | SetState value or stateVariant value not in the State's values; referenced State not declared by a Keyboard that uses the Button (W if the Button is unused) |
| VAL-009 | E | Button declares the same trigger twice |
| VAL-010 | E | GroupVariant base is not a plain Group, or an override names a Button not placed in the base |
| VAL-011 | E | Ambiguous controls per D12 |
| VAL-012 | E | Color, size or number out of range (negative sizes; font 6–96 sp; colors must parse) |
| VAL-013 | E | Asset type mismatch: an icon/image presentation must reference IMAGE/ICON; an audio slot must reference AUDIO |
| VAL-014 | W | Button has neither text nor icon/image (nothing visible) |
| VAL-015 | E | A presentation (base or state variant) with an icon or image but no visible text has no `contentDescription`: a screen reader would have nothing to say. (Was a warning until 1 October 2026) |
| VAL-016 | W | Button has no TAP binding and no other binding |
| VAL-017 | W | Unused object (not reachable from any Keyboard) |
| VAL-018 | S | Structurally identical Buttons, Layouts or Groups: reuse suggested (REL-006) |
| VAL-019 | E | CommunicationPayload with no content, or a DeliveryPolicy that delivers nothing |
| VAL-020 | E | Keyboard uses PINYIN/ROMAJI/HANGUL but no reachable Button sends tokens |
| VAL-021 | W | Duplicate `name` within a kind |
| VAL-022 | E | An effective key face binds both `LONG_PRESS` and `REPEAT`, including bindings inherited from a state row or supplied by a group variant |
| VAL-023 | E | A key speaks custom text (`spokenSource: CUSTOM_TEXT` with `speak` on after the cascade), but no `speakText` applies to it |
| VAL-024 | E | An effective key presentation sets both an icon and an image, including when separate matching rows supply them |
| VAL-025 | E | Two state variants of a key can apply together (no state they both name must differ) and set the same property (a presentation field including its symbol, an action for the same trigger, or a style property) to different values |
| VAL-026 | E | A feedback layer, including the app, selects both `systemClick=true` and a sound asset |

## 8. Effects

| Type | Params | Result | Failure |
|---|---|---|---|
| CommitText | `text` | Finish composition, then commit the text | Editor refuses → no state change |
| SendInputToken | `token` | Feed the input method | — |
| DeleteBackward | — | Backspace the composition if composing; else delete the selection or one grapheme | — |
| EditorAction | `action: ENTER/DONE/GO/SEARCH/SEND/NEXT/PREVIOUS/UNDO/REDO/COPY/CUT/PASTE` | ENTER finishes pending composition first. With no composition it performs the field's inline action when available or inserts a newline. An explicit New line uses `CommitText("\n")`. SEND requires the field to advertise Android Send and asks the user to confirm unfinished composition first. The receiving app controls delivery. UNDO/REDO use the field's own history through Ctrl+Z / Ctrl+Shift+Z (D32). COPY/CUT/PASTE use the field's own commands through Ctrl+C / Ctrl+X / Ctrl+V (D33). MolliKey keeps no host history and never touches the clipboard for those commands. | Refused Send and editing shortcuts give a visible notice. Android's acceptance of a request does not confirm host delivery or a text change. |
| SetState / ToggleState | `stateId, value` / `stateId` (cycles values) | Change a runtime state value | — |
| SetStateAndReset | `stateId, value, resetStateId` | Set one state and reset another to its configured reset or initial value in one operation | Invalid transition → neither state changes |
| Navigate | `groupId` | Active Group = target; close any popup | — |
| NavigateHome | — | Active Group = the current keyboard's first group. Lets a shared group (e.g. Symbols) offer a generic "back" | — |
| ShowPopup | `groupId` | Open a popup anchored at the Button | — |
| SetInputMethod | `languageProfileId` | Finish composition; switch the active language profile | — |
| DeliverAsset | `assetId` | IMAGE: commit content if the editor accepts the MIME type, else report unsupported. AUDIO: play locally | Unsupported → visible notice; never commits other content |
| DeliverCommunicationPayload | `payloadId` | Per DeliveryPolicy, in the order audio, speech, text, image. Each step is independent | A failed step is reported; no fallback typing |
| SwitchInputMethod | — | Ask the system to switch to the next keyboard | — |
| ExtendSelection | `direction` (as MoveCursor) | Finish composition, then move the selection's extent and keep its anchor; from a collapsed cursor this starts a selection. On Android: Shift press, Shift+movement key, Shift release (verified on device: the Shift meta flag alone does not extend) | UP/DOWN in a single-line field → unavailable |
| SelectAll | — | Finish composition; the field selects all its text (its own select-all action; no text is read) | — |
| MoveCursor | `direction: LEFT/RIGHT/UP/DOWN/START/END` | Finish composition, then move with the field's own semantics: LEFT/RIGHT are visual, UP/DOWN move by line, START/END go to the ends of the whole text. On Android these are the key events a hardware keyboard sends (DPAD, Ctrl+Home/End), so no text is read | UP/DOWN in a single-line field → unavailable |
| SelectCandidate | `index` (0-based; VAL-012 rejects a negative index) | Commit that candidate; the remaining input keeps composing | No such candidate → unavailable (STYLE-006) |
| SelectHighlightedCandidate | — | Commit the highlighted candidate | No candidates → unavailable |
| CandidateNext / CandidatePrevious | — | Move the highlight by one, without wrapping | At the end or start → unavailable |

A separator that confirms a composition (for example, space in Pinyin) confirms the **highlighted** candidate. The engine receives it as `confirmOnSeparator(separator, preferred)`, an input-method capability, so no keyboard-specific code is involved. The candidate bar marks the highlighted candidate with an underline and bold text, not colour alone, and exposes it as selected.

## 9. Presentation and style

- **[STYLE-001]** Style resolution for a Button in a given context applies, per property, lowest to highest:
  1. built-in defaults;
  2. Theme styles;
  3. Keyboard `styleOverride`;
  4. Group `styleProfileId`, then Group `styleOverride`;
  5. Button `styleProfileId`, then Button `styleOverride`;
  6. the optional `Placement.background` at that key position;
  7. the matching stateVariant `styleOverride`;
  8. the interaction variant (pressed, selected or disabled) from the effective profile chain.

  The most specific non-null value wins. Absent means inherit.

  An author can select several positions in a group and set or clear their backgrounds in one undoable edit. The change applies to those positions wherever the group is used. Reusing their button definitions elsewhere does not carry the placement colour. The colour moves with the placement and also applies when a group variant supplies a replacement button at that position.
- **[STYLE-002]** A Group's surface uses Theme `groupStyleId` → Group `styleProfileId` → Group `styleOverride`, in its own chain. The keyboard background uses Theme `keyboardStyleId` → Keyboard `styleOverride`.
- **[STYLE-006]** Interaction states are **semantic facts, not visual states**. They are derived from the key's bound Effects through the Effect semantics registry (D29), never from its id, label or style. A theme chooses only how they look (FEATURES §34):
  - **disabled**: *none* of the key's bound actions can run in the current context. A key whose tap is unavailable but whose long-press still works is not disabled; only the unavailable trigger is refused, and accessibility offers only the actions that can run. Examples: a Navigate or ShowPopup target that isn't in this keyboard; an image or icon DeliverAsset when the field doesn't accept that MIME type; a missing language profile or payload. A disabled key is drawn with its `disabled` style at reduced opacity. It gives no press, feedback or gesture, is exposed as not enabled to accessibility services, and a tap only shows a notice saying why. `trigger()` never runs an unavailable action.
  - **selected**: the key's TAP action is a *choice* (a CHOICE-role Effect) and running it would choose what is already current. Examples: SetState to the current value, SetInputMethod to the active profile, Navigate to the showing group. It is drawn with the `selected` style, which by default adds an accent outline, and is exposed as selected to accessibility services.
  - Precedence: disabled, then pressed, then selected, then normal. There is no "focused" state.
- **[STYLE-003]** Style never changes geometry. Size comes from Layout and Placement.
- **[STYLE-004]** Feedback resolves per field: built-in default → App feedback → Keyboard profile → Group profile → Group `feedbackOverride` → Button profile → Button `feedbackOverride`.
- **[STYLE-008]** When `speak` is on, spoken feedback says, by `spokenSource`: DESCRIPTION (the default) the key's description, else its label; LABEL the label, else the description; CUSTOM_TEXT the resolved `speakText` (VAL-023 when missing). The text follows the key's current state variant. It is never spoken in sensitive fields (SEC-002).
- **[STYLE-007]** When `sound` is on, a key plays its resolved sound choice: the most specific layer selecting `soundAssetId` or `systemClick=true` wins. The latter clears an inherited file; an unset choice inherits. VAL-002/013 reject a missing or non-AUDIO asset; VAL-026 rejects both choices in one layer. Key sounds use a low-latency player and are silent when the ringer is in silent or vibrate mode. If the asset can't be played yet (still loading, or unreadable), the system click plays instead.
- **[STYLE-005]** Resolution is deterministic and records the level that supplied each property (the explain facility).

## 10. Activation

- **[ACT-001]** Authoring saves an editable Workspace. Activation follows these steps:
  1. validate; any error aborts;
  2. compile into an immutable CompiledKeyboard set with a SHA-256 hash of the canonical JSON;
  3. mark the new generation pending, then write its compiled JSON to `generations/<n>.json` with its hash, via temp files, fsync and atomic rename;
  4. verify the generation and atomically replace `ACTIVE` with its number. The selected generation can be loaded even if process interruption leaves its pending marker.
- **[ACT-002]** The IME loads `ACTIVE`, then verifies the hash. With a readable pointer it falls back to the newest verifiable earlier eligible generation when needed. A pending generation can load when the pointer selects it. A missing pointer or malformed pointer contents retain the historical fallback to unmarked generations. If storage prevents reading the pointer itself, keep the process’s last verified live generation or try verified generations with a publication receipt. A receipt is written after `ACTIVE` selects the generation and can confirm it during a physical read failure even when its pending marker remains. If no generation can be established, the IME uses the built-ins. Dictionary cleanup waits when a retained generation’s source or the active pointer cannot establish the required references.
- **[ACT-003]** The two newest verified generations are kept. Older ones are deleted only after a successful activation.
- **[ACT-006]** Each generation stores its source configuration, with the source's own hash, next to the compiled output. Compiled bundles carry a `format` number (currently **17**, D30):
  - the source is the durable truth, and it is never rewritten;
  - compiled output that is outdated, corrupt or missing is rebuilt from a source that verifies and still compiles, and the rebuilt output is stored;
  - a source that fails its hash (accidental corruption; the hashes are not tamper-proof, see D30) or no longer compiles is never used, and loading falls back to the previous known-good generation, then to the built-ins;
  - a failed activation leaves the published generation untouched;
  - new activations validate and compile the exact decoded source stored with the derivative. For a verified already-published generation, rebuilding still admits the aggregate state-face combinations accepted before the strengthened VAL-022/024/025 checks. All earlier validation rules still apply to that recovery source;
  - generations stored before source hashes existed are rebuilt only while their compiled bytes are intact.
- **[ACT-004]** All reads and writes of configuration go through `ConfigurationService` (D23). Drafts may hold invalid work in progress. Typed edits are applied only if the draft stays activatable. Activation publishes the new active configuration to observers, and the IME rebuilds its session immediately if it is on screen.
- **[ACT-005]** Only the app's data layer may construct the implementation. UI and IME code may not import the storage, codec, compiler, validator, editing or template packages (mechanically enforced).

## 11. Privacy and security

- **[SEC-001]** No INTERNET permission. Typed text is never logged or persisted by the IME, except the explicitly opted-in local word-learning store (D49); learning is off by default and forbidden in sensitive fields.
- **[SEC-002]** In password and no-personalized-learning fields, feedback speech is disabled and nothing is recorded.
- **[SEC-003]** Imported workspaces are size-bounded (JSON ≤ 2 MB, ≤ 5,000 objects) and validated before use. Asset paths must stay inside the store directory.
- **[SEC-004]** Assets are shared with editors only through a read-only FileProvider URI with a temporary grant.
- **[SEC-005]** Configuration values never become file-system paths unchecked. Asset MIME types must match `(image|audio)/[a-z0-9.+-]+` (VAL-013). The Android layer also sanitizes derived file names and verifies canonical containment.
- **[SEC-006]** Geometry arithmetic in validation uses overflow-safe (Long) bounds. Layout gaps and padding are bounded (0–64 dp).
- **[SEC-007]** The IME never reads selected text to decide behavior. Selection bounds come from `onUpdateSelection`. Surrounding-text reads are bounded and transient: grapheme delete starts at 32 UTF-16 units and doubles only when needed to prove a boundary, up to 4,096 (D96); eligible sentence-capital fallback reads four, chosen suggestion routes and acceptance validation read 64, and empty-field detection reads one before/after. Deletion validates the connection, selection and overlap between growing snapshots, and leaves an unproven partial cluster intact. Expanded deletion context stays local and is never sent to a suggestion provider. Host caps/completions are used through their public contracts (D91). Suggestion reads are gated by field eligibility, provider choice, composition and collapsed selection. A provider receives only its declared word context; no general editor history is retained.
- **[SEC-008]** ClipboardPolicy v1 (D33) was superseded for optional copied-text chips by **D50**. Copy/cut/paste keys remain the host field's commands. When explicitly enabled, RecentClips observes eligible clipboard text only while the keyboard is visible, ignores sensitive/private copies and fields, keeps a bounded in-memory set and forgets it when hidden (D51). It never persists or logs copies. The clipboard is outside app-file backups; protected phone tests skip explicit clipboard fixtures and disable incidental chips (D93).

## 12. Accessibility

- **[A11Y-001]** Every key is exposed as a virtual view with a label: `contentDescription`, else its text. It has a click action, plus long-click where bound. Its state description is taken from a matching stateVariant's contentDescription.
- **[A11Y-002]** Popup Buttons are reachable by accessibility actions without a long-press gesture.
- **[A11Y-003]** Text sizes use sp. Built-in themes meet 4.5:1 contrast for key labels. A high-contrast theme is provided.
