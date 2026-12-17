package dev.mollikey.core.templates

import dev.mollikey.core.model.*

/**
 * Built-in workspace, authored for this project. It demonstrates the reuse philosophy:
 * one Latin group serves English, Pinyin and Romaji (LANG-006); French is a sparse variant (REL-005);
 * the symbols group is shared by every keyboard; all styling comes from themes and profiles.
 */
object Templates {
    /**
     * D54: bump whenever the built-ins change. A draft holding older ones gets these instead when it is loaded
     * (BuiltInSync); 1: symbols in the dynamic bar and its tools panel. 2: the built-in feedback profiles set only what
     * makes them different, so the app's feedback (D62) reaches every built-in keyboard. 3: the case state's sentence-start value (D67). 4: the contextual bar (D72).
     */
    const val VERSION = 8 // Light theme contrast, command-key foreground, and matched popup-row (4-col) + popup-row-1..3 layouts. Version 7 added Space drag-step cursor scrub.

    fun workspace(): Workspace = Builder().build()
}

private class Builder {
    private val buttons = LinkedHashMap<String, Button>()
    private val effects = LinkedHashMap<String, Effect>()
    private val groups = mutableListOf<Group>()
    private val variants = mutableListOf<GroupVariant>()

    private fun fx(e: Effect): String { effects.putIfAbsent(e.id, e); return e.id }
    private fun btn(b: Button): String { buttons.putIfAbsent(b.id, b); return b.id }
    private fun slug(s: String) = s.codePoints().toArray().joinToString("-") { "%x".format(it) }

    fun build(): Workspace {

        val layouts = listOf(
            Layout("qwerty", rows = 4, columns = 20, keyWidthUnit = 2),
            Layout("arabic", rows = 4, columns = 22, horizontalDirection = HorizontalDirection.RTL, keyWidthUnit = 2),
            Layout("popup-row", rows = 1, columns = 4, padding = 6f),
            Layout("popup-row-1", rows = 1, columns = 1, padding = 6f),
            Layout("popup-row-2", rows = 1, columns = 2, padding = 6f),
            Layout("popup-row-3", rows = 1, columns = 3, padding = 6f),
            Layout("aac-4x4", rows = 4, columns = 4, horizontalGap = 8f, verticalGap = 8f, padding = 8f),
            Layout("emoji", rows = 3, columns = 8),
            Layout("toolbar", rows = 1, columns = BarTools.defaults.size),
        )
        val states = listOf(
            StateDef("case", listOf("lower", "upper"), initial = "lower", lifetime = StateLifetime.ONE_SHOT, sentenceStartValue = "upper"),
            StateDef("caps-lock", listOf("off", "on"), initial = "off"),
            StateDef("hangul-shift", listOf("off", "on"), initial = "off", lifetime = StateLifetime.ONE_SHOT),
        )

        // Shared controls ------------------------------------------------------------------------------------------
        val del = btn(Button("delete", presentation = Presentation(text = "⌫", contentDescription = "Delete"),
            bindings = listOf(Binding(Trigger.TAP, fx(Effect.DeleteBackward("delete-backward"))), Binding(Trigger.REPEAT, "delete-backward")),
            styleProfileId = "command-key"))
        val space = btn(Button("space", presentation = Presentation(text = "space", contentDescription = "Space"),
            bindings = listOf(
                Binding(Trigger.TAP, fx(Effect.CommitText("commit-space", " "))),
                Binding(Trigger.LONG_PRESS, fx(Effect.SwitchInputMethod("switch-ime"))),
                Binding(Trigger.DRAG_STEP_LEFT, fx(Effect.MoveCursor("move-cursor-left", CursorDirection.LEFT))),
                Binding(Trigger.DRAG_STEP_RIGHT, fx(Effect.MoveCursor("move-cursor-right", CursorDirection.RIGHT))),
            )))
        val enter = btn(Button("enter", presentation = Presentation(text = "⏎", contentDescription = "Enter"),
            bindings = listOf(Binding(Trigger.TAP, fx(Effect.EditorAction("editor-enter", EditorActionKind.ENTER)))), styleProfileId = "accent-key"))
        val comma = punct(",", "comma"); val period = punct(".", "period")
        val toSymbols = nav("to-symbols", "?123", "Symbols", "symbols")
        val toEmoji = nav("to-emoji", "☺", "Emoji", "emoji")
        val home = btn(Button("home", presentation = Presentation(text = "ABC", contentDescription = "Back"),
            bindings = listOf(Binding(Trigger.TAP, fx(Effect.NavigateHome("navigate-home")))), styleProfileId = "command-key"))

        // Latin letters send tokens, so one group serves direct, Pinyin and Romaji input -------------------------------
        val latinRows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        LatinShift.effects.forEach(::fx)
        val shift = btn(LatinShift.button)
        val latin = mutableListOf<Placement>()
        latinRows.forEachIndexed { r, row ->
            val offset = when (r) { 0 -> 0; 1 -> 1; else -> 3 }
            row.forEachIndexed { i, ch -> latin += Placement(letter(ch), r, offset + i * 2, columnSpan = 2) }
        }
        latin += Placement(shift, 2, 0, columnSpan = 3); latin += Placement(del, 2, 17, columnSpan = 3)
        latin += bottomRow(toSymbols, comma, space, period, enter, toEmoji)
        groups += Group("latin", name = "Latin letters", layoutId = "qwerty", placements = latin)

        // French: a sparse variant — only the long-press accents differ --------------------------------------------------
        val fr = mapOf('e' to "éèêë", 'a' to "àâæ", 'c' to "ç", 'u' to "ùûü", 'i' to "îï", 'o' to "ôœ")
        variants += GroupVariant("latin-fr", name = "Latin letters (French)", baseGroupId = "latin",
            overrides = fr.map { (ch, alts) ->
                val popup = "fr-$ch-popup"
                val popupLayout = if (alts.length == 4) "popup-row" else "popup-row-${alts.length}"
                groups += Group(popup, layoutId = popupLayout, placements = alts.mapIndexed { i, a -> Placement(letter(a), 0, i) })
                VariantOverride(buttonId = "key-$ch", trigger = Trigger.LONG_PRESS, effectId = fx(Effect.ShowPopup("show-$popup", popup)))
            })

        // Symbols (shared by all keyboards) --------------------------------------------------------------------------
        val symRows = listOf("1234567890", "@#€%&-+()", "*\"':;!?/")
        val sym = mutableListOf<Placement>()
        symRows.forEachIndexed { r, row ->
            val offset = if (r == 0) 0 else if (r == 1) 1 else 2
            row.forEachIndexed { i, ch -> sym += Placement(punct(ch.toString(), "sym-${slug(ch.toString())}"), r, offset + i * 2, columnSpan = 2) }
        }
        sym += Placement(del, 2, 18, columnSpan = 2)
        sym += bottomRow(home, comma, space, period, enter, toEmoji)
        groups += Group("symbols", name = "Symbols", layoutId = "qwerty", placements = sym)

        // Emoji (strings, including ZWJ and skin-tone sequences) ----------------------------------------------------
        val emoji = listOf("😀", "😂", "❤️", "👍", "👍🏽", "🙏", "🎉", "😢", "👩‍💻", "🇵🇹", "🔥", "✅", "🤔", "😴", "🍕", "☕")
        val emo = emoji.mapIndexed { i, e -> Placement(punct(e, "emoji-${slug(e)}"), i / 8, i % 8) }.toMutableList()
        emo += Placement(home, 2, 0, columnSpan = 2)
        emo += Placement(space, 2, 2, columnSpan = 4); emo += Placement(del, 2, 6, columnSpan = 2)
        groups += Group("emoji", name = "Emoji", layoutId = "emoji", placements = emo.filter { it.row < 3 })

        // Korean 2-set -----------------------------------------------------------------------------------------------
        val hRows = listOf("ㅂㅈㄷㄱㅅㅛㅕㅑㅐㅔ", "ㅁㄴㅇㄹㅎㅗㅓㅏㅣ", "ㅋㅌㅊㅍㅠㅜㅡ")
        val hShift = mapOf('ㅂ' to 'ㅃ', 'ㅈ' to 'ㅉ', 'ㄷ' to 'ㄸ', 'ㄱ' to 'ㄲ', 'ㅅ' to 'ㅆ', 'ㅐ' to 'ㅒ', 'ㅔ' to 'ㅖ')
        val hangul = mutableListOf<Placement>()
        hRows.forEachIndexed { r, row ->
            val offset = when (r) { 0 -> 0; 1 -> 1; else -> 3 }
            row.forEachIndexed { i, ch -> hangul += Placement(jamo(ch, hShift[ch]), r, offset + i * 2, columnSpan = 2) }
        }
        hangul += Placement(btn(Button("hangul-shift", presentation = Presentation(text = "⇧", contentDescription = "Shift"),
            bindings = listOf(Binding(Trigger.TAP, fx(Effect.ToggleState("toggle-hangul-shift", "hangul-shift")))), styleProfileId = "command-key",
            stateVariants = listOf(StateVariant(StateCondition("hangul-shift", "on"), presentation = Presentation(text = "⇧", contentDescription = "Shift, on"),
                styleOverride = StyleProperties(background = "#FF2B5CC2", foreground = "#FFFFFFFF"))))), 2, 0, columnSpan = 3)
        hangul += Placement(del, 2, 17, columnSpan = 3)
        hangul += bottomRow(toSymbols, comma, space, period, enter, toEmoji)
        groups += Group("hangul", name = "Hangul 2-set", layoutId = "qwerty", placements = hangul)

        // Arabic (right-to-left layout; direct Unicode text, shaping left to the platform) ----------------------------
        val aRows = listOf("ضصثقفغعهخحج", "شسيبلاتنمكط", "ئءؤرىةوزظد")
        val arabic = mutableListOf<Placement>()
        aRows.forEachIndexed { r, row ->
            row.forEachIndexed { i, ch -> arabic += Placement(punct(ch.toString(), "ar-${slug(ch.toString())}"), r, i * 2, columnSpan = 2) }
        }
        arabic += Placement(del, 2, 20, columnSpan = 2)
        arabic += Placement(toSymbols, 3, 0, columnSpan = 3); arabic += Placement(punct("،", "ar-comma"), 3, 3, columnSpan = 2)
        arabic += Placement(space, 3, 5, columnSpan = 10); arabic += Placement(period, 3, 15, columnSpan = 2)
        arabic += Placement(enter, 3, 17, columnSpan = 3); arabic += Placement(toEmoji, 3, 20, columnSpan = 2)
        groups += Group("arabic", name = "Arabic", layoutId = "arabic", placements = arabic)

        // AAC communication board -----------------------------------------------------------------------------------
        val aac = listOf(
            Triple("water", "Water", "I would like some water"), Triple("food", "Hungry", "I am hungry"),
            Triple("yes", "Yes", "Yes"), Triple("no", "No", "No"),
            Triple("help", "Help", "Please help me"), Triple("toilet", "Toilet", "I need the toilet"),
            Triple("happy", "Happy", "I feel happy"), Triple("tired", "Tired", "I am tired"),
        )
        val payloads = aac.map { (id, _, text) -> CommunicationPayload("say-$id", text = text, imageAssetId = "img-$id", deliveryPolicyId = "speak-and-type") }
        val aacPlacements = aac.mapIndexed { i, (id, label, text) ->
            Placement(btn(Button("aac-$id", presentation = Presentation(text = label, imageAssetId = "img-$id", contentDescription = text),
                bindings = listOf(Binding(Trigger.TAP, fx(Effect.DeliverCommunicationPayload("deliver-say-$id", "say-$id")))), styleProfileId = "aac-tile")), i / 4, i % 4)
        }.toMutableList()
        aacPlacements += Placement(btn(Button("aac-chime", presentation = Presentation(text = "🔔 Chime", contentDescription = "Play attention chime"),
            bindings = listOf(Binding(Trigger.TAP, fx(Effect.DeliverAsset("play-chime", "audio-chime")))), styleProfileId = "aac-tile")), 2, 0, columnSpan = 2)
        aacPlacements += Placement(btn(Button("aac-emergency", presentation = Presentation(text = "Emergency", contentDescription = "Open emergency phrases"),
            bindings = listOf(Binding(Trigger.TAP, fx(Effect.Navigate("to-emergency", "aac-emergency")))),
            styleOverride = StyleProperties(background = "#FFB00020", foreground = "#FFFFFFFF", fontWeight = 700))), 2, 2, columnSpan = 2)
        aacPlacements += Placement(nav("aac-letters", "ABC", "Letters", "latin"), 3, 0, columnSpan = 2)
        aacPlacements += Placement(del, 3, 2); aacPlacements += Placement(space, 3, 3)
        groups += Group("aac-board", name = "Communication board", layoutId = "aac-4x4", placements = aacPlacements, feedbackProfileId = "spoken")

        val emergency = listOf("I need help now" to "help-now", "Call my carer" to "call-carer", "I am in pain" to "pain", "I can't breathe" to "breathe")
        val emPayloads = emergency.map { (t, id) -> CommunicationPayload("em-$id", text = t, deliveryPolicyId = "speak-and-type") }
        val emPlacements = emergency.mapIndexed { i, (t, id) ->
            Placement(btn(Button("em-$id", presentation = Presentation(text = t),
                bindings = listOf(Binding(Trigger.TAP, fx(Effect.DeliverCommunicationPayload("deliver-em-$id", "em-$id")))))), i / 2, (i % 2) * 2, columnSpan = 2)
        }.toMutableList()
        emPlacements += Placement(nav("em-back", "Back", "Back to communication board", "aac-board"), 2, 0, columnSpan = 4)
        groups += Group("aac-emergency", name = "Emergency phrases", layoutId = "aac-4x4", placements = emPlacements,
            styleOverride = StyleProperties(background = "#FF000000", foreground = "#FFFFEB3B", fontSizeSp = 22f, fontWeight = 700, borderWidthDp = 2f, borderColor = "#FFFFEB3B"))

        // Styles, themes, feedback, language --------------------------------------------------------------------------
        val styles = listOf(
            StyleProfile("dark-surface", name = "Dark background", normal = StyleProperties(background = "#FF121214")),
            StyleProfile("dark-key", name = "Dark keys", normal = StyleProperties(background = "#FF2E2E33", foreground = "#FFF5F5F7", cornerRadiusDp = 8f),
                pressed = StyleProperties(background = "#FF4A4A52")),
            StyleProfile("light-surface", name = "Light background", normal = StyleProperties(background = "#FFE4E6EA")),
            StyleProfile("light-key", name = "Light keys", normal = StyleProperties(background = "#FFFFFFFF", foreground = "#FF111114", cornerRadiusDp = 8f),
                pressed = StyleProperties(background = "#FFC9CCD2")),
            StyleProfile("hc-surface", name = "High-contrast background", normal = StyleProperties(background = "#FF000000")),
            StyleProfile("hc-key", name = "High-contrast keys", normal = StyleProperties(background = "#FF000000", foreground = "#FFFFFFFF", borderWidthDp = 2f, borderColor = "#FFFFFFFF", fontWeight = 700),
                pressed = StyleProperties(background = "#FF333333")),
            StyleProfile("command-key", name = "Command keys", normal = StyleProperties(background = "#FF404048", foreground = "#FFFFFFFF", fontSizeSp = 20f)),
            StyleProfile("accent-key", name = "Accent keys", normal = StyleProperties(background = "#FF2F6FDB", foreground = "#FFFFFFFF"), pressed = StyleProperties(background = "#FF2356AD")),
            StyleProfile("aac-tile", name = "Communication tiles", normal = StyleProperties(fontSizeSp = 16f, cornerRadiusDp = 14f, paddingDp = 6f)),
            StyleProfile("popup", name = "Pop-ups", normal = StyleProperties(background = "#FF26262B")),
            StyleProfile("candidate", name = "Suggestions", normal = StyleProperties(foreground = "#FFF5F5F7", fontSizeSp = 20f)),
            StyleProfile("light-candidate", name = "Light suggestions", normal = StyleProperties(foreground = "#FF111114", fontSizeSp = 20f)),
        )
        val themes = listOf(
            Theme("dark", name = "Dark", keyboardStyleId = "dark-surface", buttonStyleId = "dark-key", popupStyleId = "popup", candidateStyleId = "candidate"),
            Theme("light", name = "Light", keyboardStyleId = "light-surface", buttonStyleId = "light-key", popupStyleId = "light-surface", candidateStyleId = "light-candidate"),
            Theme("high-contrast", name = "High contrast", keyboardStyleId = "hc-surface", buttonStyleId = "hc-key", popupStyleId = "hc-surface", candidateStyleId = "candidate"),
        )
        val feedback = listOf(
            FeedbackProfile("standard", name = "Standard"),   // D62: inherits the app's (and the built-in defaults: light haptic, no sound)
            FeedbackProfile("spoken", name = "Spoken", speak = true),   // D62: only speech is its own; the rest is the app's
        )
        val writing = listOf(WritingSystem("latin", "Latn", name = "Latin"), WritingSystem("han", "Hans", name = "Chinese characters"), WritingSystem("kana", "Jpan", name = "Japanese"),
            WritingSystem("hangul", "Hang", name = "Hangul"), WritingSystem("arabic", "Arab", TextDirection.RTL, name = "Arabic"))
        val langs = listOf(
            LanguageProfile("en", "en", listOf("latin"), name = "English"), LanguageProfile("fr", "fr", listOf("latin"), name = "French"),
            LanguageProfile("zh-pinyin", "zh-Hans", listOf("han"), InputMethodKind.PINYIN, name = "Chinese (Pinyin)"),
            LanguageProfile("ja-romaji", "ja", listOf("kana"), InputMethodKind.ROMAJI_KANA, name = "Japanese (Romaji)"),
            LanguageProfile("ko", "ko", listOf("hangul"), InputMethodKind.HANGUL_2SET, name = "Korean"),
            LanguageProfile("ar", "ar", listOf("arabic"), name = "Arabic"),
        )
        val latinStates = listOf("case", "caps-lock")

        // The bar's toolbar (D50): ordinary keys in an ordinary group, which a copy lets people change like any other.
        // Symbols, one family (D54): the catalog's tools, as plain keys.
        val tools = BarTools.defaults.map { BarTools.tool(it) }.map { t ->
            btn(Button("tool-${t.key}", name = t.said, presentation = Presentation(symbol = t.symbol, contentDescription = t.said),
                bindings = listOf(Binding(Trigger.TAP, fx(t.effect("tool-${t.key}")))), barWhen = t.barWhen))
        }
        groups += Group("toolbar", name = "Bar tools", layoutId = "toolbar", placements = tools.mapIndexed { i, b -> Placement(b, 0, i) })

        val keyboards = listOf(
            Keyboard("english", "English", listOf("latin", "symbols", "emoji"), latinStates, "en", "standard", "dark"),
            Keyboard("french", "Français", listOf("latin-fr", "symbols", "emoji"), latinStates, "fr", "standard", "dark"),
            Keyboard("chinese-pinyin", "中文 拼音", listOf("latin", "symbols", "emoji"), latinStates, "zh-pinyin", "standard", "dark"),
            Keyboard("japanese-romaji", "日本語 ローマ字", listOf("latin", "symbols", "emoji"), latinStates, "ja-romaji", "standard", "dark"),
            Keyboard("korean", "한국어", listOf("hangul", "symbols", "emoji"), listOf("hangul-shift"), "ko", "standard", "dark"),
            Keyboard("arabic", "العربية", listOf("arabic", "symbols", "emoji"), emptyList(), "ar", "standard", "dark"),
            Keyboard("communication", "Communication (AAC)", listOf("aac-board", "latin", "symbols", "emoji"), latinStates, "en", "spoken", "high-contrast",
                barSteady = true),   // D72 (owner): a communication board's bar never changes under the finger
        ).map { it.copy(toolbarGroupId = "toolbar") }
        val assets = aac.map { (id, label, _) -> Asset("img-$id", AssetType.IMAGE, "image/png", "builtin/$id.png", name = "$label picture") } +
            Asset("audio-chime", AssetType.AUDIO, "audio/wav", "builtin/chime.wav", name = "Chime")

        return Workspace(
            keyboards = keyboards, groups = groups.toList(), groupVariants = variants.toList(), layouts = layouts,
            buttons = buttons.values.toList(), effects = effects.values.toList(), states = states, assets = assets,
            feedbackProfiles = feedback, styleProfiles = styles, themes = themes,
            payloads = payloads + emPayloads, deliveryPolicies = listOf(DeliveryPolicy("speak-and-type", speakText = true, commitText = true)),
            languageProfiles = langs, writingSystems = writing, builtInVersion = Templates.VERSION,
        )
    }

    /** A letter key sends a token; state variants supply the upper-case face (D6), with no Shift-specific code. */
    private fun letter(ch: Char): String {
        val lower = ch.toString(); val upper = ch.uppercaseChar().toString()
        val id = if (ch in 'a'..'z') "key-$ch" else "key-${slug(lower)}"
        val up = Binding(Trigger.TAP, fx(Effect.SendInputToken("token-${slug(upper)}", upper)))
        return btn(Button(id, presentation = Presentation(text = lower, contentDescription = lower),
            bindings = listOf(Binding(Trigger.TAP, fx(Effect.SendInputToken("token-${slug(lower)}", lower)))),
            stateVariants = if (upper == lower) emptyList() else listOf(
                StateVariant(StateCondition("case", "upper"), presentation = Presentation(text = upper, contentDescription = upper), bindings = listOf(up)),
                StateVariant(StateCondition("caps-lock", "on"), presentation = Presentation(text = upper, contentDescription = upper), bindings = listOf(up)),
            )))
    }

    private fun jamo(ch: Char, shifted: Char?): String {
        val id = "jamo-${slug(ch.toString())}"
        return btn(Button(id, presentation = Presentation(text = ch.toString()),
            bindings = listOf(Binding(Trigger.TAP, fx(Effect.SendInputToken("token-${slug(ch.toString())}", ch.toString())))),
            stateVariants = if (shifted == null) emptyList() else listOf(StateVariant(StateCondition("hangul-shift", "on"),
                presentation = Presentation(text = shifted.toString()),
                bindings = listOf(Binding(Trigger.TAP, fx(Effect.SendInputToken("token-${slug(shifted.toString())}", shifted.toString())))))),
        ))
    }

    private fun punct(text: String, id: String): String =
        btn(Button(id, presentation = Presentation(text = text), bindings = listOf(Binding(Trigger.TAP, fx(Effect.CommitText("commit-${slug(text)}", text))))))

    private fun nav(id: String, label: String, description: String, group: String): String =
        btn(Button(id, presentation = Presentation(text = label, contentDescription = description),
            bindings = listOf(Binding(Trigger.TAP, fx(Effect.Navigate("navigate-$group", group)))), styleProfileId = "command-key"))

    private fun bottomRow(left: String, comma: String, space: String, period: String, enter: String, right: String) = listOf(
        Placement(left, 3, 0, columnSpan = 3), Placement(comma, 3, 3, columnSpan = 2), Placement(space, 3, 5, columnSpan = 8),
        Placement(period, 3, 13, columnSpan = 2), Placement(enter, 3, 15, columnSpan = 3), Placement(right, 3, 18, columnSpan = 2),
    )
}
