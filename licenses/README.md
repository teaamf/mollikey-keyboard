# Unicode character-boundary data

The generated grapheme metadata and test vectors derive from Unicode **17.0.0** under [Unicode License V3](Unicode-LICENSE.txt). The same notice is packaged in the core JAR's `META-INF/Unicode-LICENSE.txt` and the Android application's `assets/licenses/Unicode-LICENSE.txt`.

`tools/generate_graphemes.py` names the fixed official URLs and SHA-256 checksums. Run `python tools/generate_graphemes.py --download` to retrieve missing development inputs and regenerate the tables and external test fixture. Use `--source-dir <verified files> --check` to verify the checked-in output without network access or writes. The application uses only compiled tables; generation and downloads are development operations.

The rules are [UAX #29 revision 47](https://www.unicode.org/reports/tr29/tr29-47.html), extended grapheme clusters. The tests exercise every supplied true prefix boundary in the pinned [GraphemeBreakTest](https://www.unicode.org/Public/17.0.0/ucd/auxiliary/GraphemeBreakTest.txt). This data describes character boundaries and contains no user vocabulary. Complete-input boundary tests and the keyboard's bounded editor-context behavior are separate claims.
