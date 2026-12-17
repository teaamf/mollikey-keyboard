# MolliKey and your privacy

A keyboard sees everything you type, so this page says what MolliKey does with it. It is about MolliKey itself. Apps you
type into, suggestion plugins you choose, and Android's own services have their own rules.

## In short

- MolliKey asks for **no internet permission**, and its build checks that no library adds one. Without that permission,
  Android does not let MolliKey open network connections itself. (This rests on Android's permission model and on the
  source and build checks below, not on an independent audit.)
- There is **no account, analytics, telemetry or crash reporting**.
- MolliKey **doesn't log what you type**. Its diagnostic log lines contain only startup timings.
- Your text can still leave MolliKey in the ways listed below. Each of them is your choice or the normal job of a
  keyboard.

## Where your text goes

| Where | What happens |
|---|---|
| The app you are typing into | MolliKey sends your text to that app; that is what a keyboard does. What the app does with it is up to that app. |
| A suggestion plugin you choose | Plugins are separate apps. MolliKey sends them only the word you are typing, the word before it and the keyboard language. Plugins are off until you choose one, and the Phone services page says whether a plugin declares that it may use the network. MolliKey can't check what a plugin really does. |
| Android's spell checker, autofill or personal dictionary | Used only when you turn them on in MolliKey. They belong to Android or to another app. |
| Speech | MolliKey uses only voices that Android reports as installed and not needing the network. It relies on what the speech engine reports. |
| Clipboard | Copy, cut and paste use the app's own commands. MolliKey can show your recent copies as chips in the bar (on by default; you can turn them off). They are kept in memory only, never saved or sent, hidden in password fields and for items Android marks as sensitive, and cleared when the keyboard hides. |
| Pictures and recordings on keys | Sent to an app only when you tap such a key, and only if that app accepts them. |
| Exported keyboards | `.mollikey` files are written where you choose, and they contain your keyboard's pictures and sounds. Who you share them with is up to you. |

## Password and private fields

In password fields, and in fields that ask keyboards not to learn, MolliKey:

- doesn't learn words;
- doesn't ask plugins or show suggestions;
- doesn't show clipboard chips;
- doesn't speak keys.

MolliKey recognises these fields from what the app tells Android. If an app doesn't mark a field as a password, MolliKey
can't know.

## What is stored on your phone

Everything below is kept in MolliKey's private app storage:

- your keyboards and settings;
- pictures and sounds you add;
- your own word lists, and word lists that came with packs;
- if you turn on **learning** (off by default), how often you used words you typed, and which word followed which. You
  can erase this.

**Android backup and device transfer are switched off for all of MolliKey's data.** It isn't copied to a cloud backup.
It also isn't restored after a reinstall or on a new phone: export your keyboards if you want to keep them.

## Permissions

MolliKey asks for the **microphone** only when you tap Record to make a sound for a key. If you refuse, it says so, and
you can choose a sound file instead. In the source, the microphone is used only by that Record action, not while you type.

## How this was checked

The statements on this page come from reading the source and from automated checks in the build (no internet permission,
no network classes in the release build, logging and clipboard behaviour covered by unit tests). They have not been
independently audited, and this preview has been tried on only a few devices.

## Questions and problems

Please report privacy problems as described in the security policy, not in a public issue. When you report a bug, never
include passwords, personal messages or other private text.
