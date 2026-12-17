# Making a MolliKey plugin

A plugin is a separate Android app that offers suggestions to MolliKey: completion, corrections and next words. It can
do things MolliKey itself doesn't do, such as using a cloud service, a large model or a language engine of its own.
MolliKey has no internet access; a plugin may have it, and MolliKey's Phone services page says so before anyone
chooses the plugin. A plugin is never chosen by default.

## Declaring the service

```xml
<service android:name=".MySuggestions" android:exported="true" android:label="My suggestions">
    <intent-filter><action android:name="dev.mollikey.action.SUGGESTIONS" /></intent-filter>
    <meta-data android:name="dev.mollikey.capabilities" android:value="COMPLETION,SPELLING,NEXT_WORD" />
    <meta-data android:name="dev.mollikey.network" android:value="yes" />
</service>
```

- `dev.mollikey.capabilities`: any of `COMPLETION`, `SPELLING`, `NEXT_WORD`.
- `dev.mollikey.network`: `yes` if the plugin may send what it receives off the phone. Anything else is shown as
  "up to that app", because MolliKey can't check it.

## Talking to MolliKey

The service returns an `android.os.Messenger` binder from `onBind`. MolliKey binds while its keyboard is on screen and
unbinds when it hides.

**Request:** MolliKey sends a message with `what = 1` and `arg1` = request number. `replyTo` says where to answer, and
`data` holds:

| Key | Type | Meaning |
|---|---|---|
| `word` | String | The word being typed (may be empty). |
| `previous` | String | The word before it, sent only when `NEXT_WORD` is declared. |
| `language` | String | The keyboard's language code, if any. |
| `max` | int | At most this many answers are shown. |
| `wanted` | ArrayList&lt;String&gt; | The capabilities wanted now. |

**Answer:** send one message to `replyTo` with `what = 2` and the same `arg1`. Its `data` holds:

| Key | Type | Meaning |
|---|---|---|
| `texts` | ArrayList&lt;String&gt; | The suggestions. |
| `kinds` | ArrayList&lt;String&gt; | `COMPLETION`, `CORRECTION` or `NEXT_WORD`, one for each text. |

MolliKey keeps only answers of the kinds it asked for, drops blank ones, and makes the edit itself when the person taps
a suggestion. If a plugin stops answering, MolliKey tries once more and then leaves it until the keyboard opens again.

Cancellation withdraws a request that is still waiting for Android to connect, as well as its pending reply. It cannot
recall a message already delivered to the plugin. A fresh request can reuse the connection; only the latest queued
request is sent. The protocol sends only the current word, the word before it and the language: it never gives a plugin
the surrounding paragraph.

## What a plugin receives, and privacy

Whatever a plugin receives is under that app's control. A plugin that declares `dev.mollikey.network` as `yes` may send
the words it receives off the phone. Choose a plugin only if you trust the app that provides it. If you write a plugin,
say plainly in your own app what you do with the words it receives.

On Xiaomi phones, the plugin app may need **Autostart** turned on (Settings › Apps › your app) before Android lets
MolliKey connect to it.

A minimal working example is MolliKey's debug test plugin: `app/src/debug/java/dev/mollikey/app/TestPluginService.kt`.
