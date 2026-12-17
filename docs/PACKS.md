# Making a MolliKey pack

A pack is one file (`.mollikey`) that adds languages, keyboards, word lists, pictures and sounds to MolliKey. MolliKey
has no internet access: people download a pack with their browser (for example from a GitHub release) and open it with
MolliKey, share it to MolliKey, or use Library › Packs › Open a pack. Library › Packs › Get packs opens the pack site in
the browser. MolliKey shows what the pack brings and its licence before installing.

Installed packs are read-only (the built-in keyboards, unlike packs, can be changed and restored). A newer version of the same pack replaces the old one; an
older version is refused. Removing a pack keeps anything the person's own keyboards still use. Everything is undoable.

Word lists and input-method dictionaries are stored in immutable local payload versions (D69). Undo and redo select
the version belonging to the restored installation; an update never overwrites the old dictionary. Storage is staged
before the configuration is saved. Versions remain while the draft, undo/redo or a retained activation can reach
them, and unused versions are then collected. Existing installations without a payload digest still read their old
files. `InstalledPack.payloadDigest` is local installation metadata, computed by MolliKey; pack makers do not put it
in `pack.json`, and the pack format version remains 1.

An example is in [`examples/runes-example.mollikey`](examples/runes-example.mollikey). It turns Latin letters into Elder
Futhark runes using rules only, on a keyboard that reuses MolliKey's built-in letters.

## The file

A zip with:

| Entry | What it is |
|---|---|
| `pack.json` | The manifest (below). Required. |
| `configuration.json` | A MolliKey workspace holding the pack's objects: keyboards, groups, keys, languages, writing systems, themes… Same format as the JSON editor. |
| `words/<file>.txt` | Word lists, one per language (below). |
| `assets/<file>` | Pictures (PNG, JPEG, WebP) and sounds (WAV, OGG, MP3, M4A) used by the pack's keys. |
| `lexicons/<kind>.tsv` | A dictionary for an input method (below). For now the only kind is `pinyin`. |

Nothing else may be in the zip. Every file listed in `pack.json` must match its size and SHA-256. The whole pack may be
up to 96 MB.

Workspace schema 3 adds independently authored style properties across matching state variants. MolliKey still reads
schema 1 and 2 workspaces. A pack or keyboard export containing a schema 3 workspace requires a MolliKey version
that supports schema 3, even when the workspace uses no state-variant styles. The pack and keyboard archive wrapper
versions remain 1.

### `pack.json`

```json
{
  "format": "mollikey.pack",
  "version": 1,
  "id": "org.example.lang.fr",
  "name": "French words",
  "packVersion": 3,
  "description": "Everyday French words for completion and corrections.",
  "licence": "CC-BY-4.0",
  "attribution": "Word counts: Example Corpus, 2024",
  "words": [ { "key": "fr", "path": "words/fr.txt", "size": 123456, "sha256": "…" } ],
  "assets": [ { "key": "img-sun", "path": "assets/sun.png", "size": 2048, "sha256": "…" } ]
}
```

- `id`: stable across versions; lower-case letters, digits, dots and dashes.
- `packVersion`: a whole number; raise it for each release.
- `licence`: required. Use an SPDX name. MolliKey's own packs use permissive licences only (CC0, CC BY, MIT…).
- `attribution`: who made the data. Required in practice for CC BY data, and shown to the person.
- `words[].key`: the language code the list is for (`en`, `fr`, `ar`, or `x-…` for a language of your own).
- `assets[].key`: the asset id in `configuration.json` that the file belongs to. Asset paths there start with `user/`.

### Word lists

Plain UTF-8 text, one entry per line:

```
# comment lines start with #
the	5000
wait	400
waiting	300
the wait	40
```

- `word<TAB>count`: how often the word is used. Without counts, earlier lines count as more frequent.
- `first second<TAB>count`: a word pair, for next-word suggestions.

MolliKey scales each list to the same range, so a person's own short list still comes first.

### A dictionary for an input method (D60)

List it under `lexicons` in `pack.json` (`{ "key": "pinyin", "path": "lexicons/pinyin.tsv", "size": …, "sha256": "…" }`).
For Pinyin, each line is `toneless pinyin<TAB>word<TAB>weight` (`nihao	你好	48`): lower case, no tones or spaces, ü as
`v`; a higher weight comes first (the starter list uses 60–90). Installed, it is used by every keyboard that types
with Pinyin, together with the starter list. The Chinese Pinyin dictionary pack in `teaamf/-mollikey-packs` is built
this way from CC-CEDICT and jieba.

### A language made of rules

A language whose `inputMethod` is `RULES` types whatever its `rules` say: each rule is "typing `from` writes `to`".
The longest match wins (`sh` before `s`), and letters wait while a longer rule is still possible. This works for any
script, including an invented one. Use characters from the Unicode private-use area only together with a font that
has them.

```json
{ "id": "runes", "language": "x-runes", "writingSystemIds": ["runic"], "inputMethod": "RULES", "name": "Runes",
  "rules": [ { "from": "th", "to": "ᚦ" }, { "from": "a", "to": "ᚨ" } ] }
```

A keyboard in a pack may use MolliKey's built-in groups (`latin`, `symbols`, `toolbar`…) by id, as the example does.
If one of the person's objects already has an id the pack uses, the pack's object is renamed (never theirs).

## Publishing on GitHub

Attach the `.mollikey` file to a release. People tap it in their browser's downloads and choose **Open with MolliKey**.
