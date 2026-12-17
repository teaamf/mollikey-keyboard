# What a MolliKey keyboard can do

MolliKey keyboards are built from a small set of objects: buttons, groups, layouts, states, effects, input methods,
styles, feedback profiles and assets. The full model is described in [SPEC.md](SPEC.md).

A feature is a combination of those objects, not special code. For example, an AAC picture tile is an image, a
spoken message, a feedback setting and a style on an ordinary button. Before a new kind of object is added for a
feature, we check whether the feature can be expressed as:

- existing objects plus configuration;
- existing objects plus a new effect;
- existing objects plus a new input-method capability.

If many features would need special architecture, a lower layer is wrong.

## Feature list

Key: ✓ implemented and covered by automated tests; ◐ partly implemented. The tests named here are in this
repository. Device tests run on an emulator or phone (`app/src/androidTest`); the rest are JVM tests.

| Feature | How it is built | Status |
|---|---|---|
| Typing text, words, phrases and whitespace | a button whose tap commits a string | ✓ any non-empty string |
| Editor commands | delete, editor actions, cursor movement, selection, select all | ✓ |
| Shift, caps lock and other modes | states with one-shot or sticky lifetimes | ✓ |
| Switching groups, popups and long-press alternatives | navigation effects and ordinary groups | ✓ accents are a small variant of a group, not a copy |
| Gestures | tap, long press, double tap, repeat and swipes on one button | ✓ |
| Language input and composition | input methods behind one interface | ✓ direct, Pinyin, Romaji and Hangul |
| Choosing and moving through candidates | candidate effects; any key can pick a candidate | ✓ space confirms the highlighted candidate |
| Several languages on one layout; switching language | input-method switching on a shared Latin group | ✓ |
| Symbols and emoji | groups of text buttons | ✓ emoji delete as whole characters |
| Pictures, sounds and AAC boards | images and sounds on keys; delivering them to apps | ✓ pictures are sent only when the app accepts them, and a refusal is reported |
| Communication boards | speak, play locally or type a message, chosen separately | ✓ optional fallback to typed words when an app refuses a picture or recording |
| Feedback: highlight, vibration, sound | feedback profiles inherited keyboard → group → button | ✓ custom key sounds, falling back to the system click |
| Spoken feedback | speak a key's description, label or custom text | ✓ off in password and other sensitive fields |
| Themes and appearance by state | themes, styles and state variants | ✓ includes pressed, selected and disabled looks, also exposed to accessibility services |
| Custom layouts, sizes and shared layouts | layouts with placements | ✓ QWERTY, a 4×4 AAC grid, right-to-left Arabic |
| Reusing buttons and groups | references and small variants | ✓ |
| Your own states and conditional keys | state definitions and state variants | ✓ no code refers to a particular state |
| Switching to another keyboard app | long-press space | ✓ |
| Enter, Send and other editor actions | editor actions; the app's own action is kept | ✓ one key can give New line and Send on different gestures |
| Cursor keys | move left, right, up, down, start and end | ✓ up and down move by line; disabled in single-line fields |
| Selection | extend the selection in the same directions | ✓ |
| Undo and redo | the text field's own undo and redo | ✓ MolliKey records no history itself |
| Copy, cut, paste and recent copies | the app's own clipboard commands; optional recent-copy chips | ✓ chips can be switched off, are kept in memory only, are hidden for sensitive fields, expire, and are cleared when the keyboard hides; never saved or sent |
| Editing keyboards on the phone | visual editors and the configuration service | ◐ many edits are possible without JSON: keys, labels, colours, timing, gestures, groups, layouts, states, language, feedback, themes, with previews and undo. Complete no-code editing is not finished, and complex imported layouts are not fully supported |
| Preview | the same keyboard code as when typing | ✓ |
| Checking and activating a keyboard | validation rules and activation generations | ✓ saved keyboards are recompiled safely after an app upgrade |
| Import and export | `.mollikey` packages with everything a keyboard needs, including your pictures and sounds | ✓ conflicting names are renamed on import without changing existing keyboards; app settings and suggestion-provider choices are not exported |
| Built-in keyboards | ordinary keyboard data, the same as yours | ✓ |
| Settings for every keyboard | app-wide key height, feedback, timing and spacing | ✓ |
| Key preview while typing | one app setting | ✓ |
| Capitals at the start of a sentence | a state setting | ✓ |
| Phone-local personal words | an explicit choice to use Android's personal dictionary for spelling and completion | ✓ off unless chosen; the words are not copied into MolliKey's own word store, learning or exports |
| Speech output | only voices that Android reports as installed and not needing the network | ✓ unavailable speech is reported. MolliKey relies on what the voice reports; it cannot check what a speech engine actually does |

## Limits

- The test results describe the automated tests. They don't show that typing feels as good as other keyboards, or that
  the keyboard has been tested with many people.
- Language support beyond the input methods listed above, broader device coverage and complete no-code editing are
  still open.
- MolliKey itself asks for no internet permission. Optional suggestion plugins are separate apps and may use the
  network; see [PLUGINS.md](PLUGINS.md).
