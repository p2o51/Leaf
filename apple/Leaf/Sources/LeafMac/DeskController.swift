import AppKit
import Combine
import LeafCore

/// The text view: pastes are plain text and marked as pasted (来源); drags bring only text.
final class DeskTextView: NSTextView {
    var pasting = false

    override func paste(_ sender: Any?) {
        guard let string = NSPasteboard.general.string(forType: .string) else { return NSSound.beep() }
        pasting = true
        defer { pasting = false }
        insertText(Self.clean(string), replacementRange: rangeForUserTextChange)
    }

    /// Words copied off a page with photos carry the cards' own character, which the desk must refuse;
    /// other systems' line ends would stay in the words sent to Notion.
    static func clean(_ string: String) -> String {
        string.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n").replacingOccurrences(of: "\u{FFFC}", with: "")
    }

    override var readablePasteboardTypes: [NSPasteboard.PasteboardType] { [.string] }
    override var acceptableDragTypes: [NSPasteboard.PasteboardType] { [.string] }
}

/// The 写作台 on the Mac: the whole essay in ONE TextKit 2 text view, as Markdown, like the Android desk
/// (Leaf PR #15). The first line is the title. Blocks Leaf only shows (photos, files, rules, synced
/// scribbles, paragraphs Notion holds more of) sit in the text as attachment characters (U+FFFC) that
/// can't be typed over, so the writing is never cut into one field per paragraph.
///
/// Speed rules from the spike (apple/EditorSpike, p99 under 3.4 ms a keystroke on 56k characters):
/// 专注, 文风 and 来源 are *rendering attributes* (repaint only, the storage is never touched); only
/// Markdown styling (heading sizes, quiet markers) changes the storage, and only for the edited paragraphs.
@MainActor
final class DeskController: NSObject, NSTextViewDelegate, NSTextStorageDelegate {
    static let writeAfter: TimeInterval = 0.6
    /// Somebody who never pauses is still written down this often.
    static var writeAtLeastEvery: TimeInterval = 5
    static let attachmentChar: unichar = DeskPage.card
    static let column: CGFloat = 680

    let scrollView = NSScrollView()
    let textView: DeskTextView
    private let model: AppModel
    private let settings: DeskSettings
    private(set) var essayId: String?

    /// The essay as last laid out or written.
    private var page = DeskPage(title: "", blocks: [])
    /// Per UTF-16 character of the whole text: typed or pasted.
    private var origins: [Origin] = []
    private var hits: [StyleHit] = []

    private var loading = false
    /// Typed and not yet handed to the store.
    private(set) var unwritten = false
    private var unwrittenSince = Date.distantPast
    /// Counts edits, so that what was fetched for the page is dropped when a key came in between.
    private var edits = 0
    private var lastEdit = Date.distantPast
    private var writeTimer: Timer?
    private var adoptTimer: Timer?
    /// The input method is composing: letters on the page that are not words yet. Replacing the text now,
    /// or touching the selection, would throw the composition away.
    private var composing: Bool { textView.hasMarkedText() }
    private var styleTask: Task<Void, Never>?
    private var bag: Set<AnyCancellable> = []

    private var ink: NSColor { .textColor }
    private var quiet: NSColor { .tertiaryLabelColor }
    private var pasted: NSColor { NSColor(name: nil) { $0.bestMatch(from: [.darkAqua, .aqua]) == .darkAqua ? NSColor(srgbRed: 0.68, green: 0.70, blue: 1, alpha: 1) : NSColor(srgbRed: 0.23, green: 0.25, blue: 0.80, alpha: 1) } }
    private var leaf: NSColor { NSColor(name: nil) { $0.bestMatch(from: [.darkAqua, .aqua]) == .darkAqua ? NSColor(srgbRed: 0.66, green: 0.84, blue: 0.31, alpha: 1) : NSColor(srgbRed: 0.18, green: 0.42, blue: 0, alpha: 1) } }
    private var styleMark: NSColor { NSColor(name: nil) { $0.bestMatch(from: [.darkAqua, .aqua]) == .darkAqua ? NSColor(srgbRed: 0.85, green: 0.76, blue: 0.35, alpha: 0.28) : NSColor(srgbRed: 0.95, green: 0.82, blue: 0.30, alpha: 0.35) } }

    init(model: AppModel) {
        self.model = model
        self.settings = model.desk
        // usingTextLayoutManager: true = TextKit 2 (NSTextLayoutManager + NSTextContentStorage).
        textView = DeskTextView(usingTextLayoutManager: true)
        super.init()

        scrollView.hasVerticalScroller = true
        scrollView.autohidesScrollers = true
        scrollView.drawsBackground = true
        scrollView.backgroundColor = .textBackgroundColor
        scrollView.documentView = textView

        textView.autoresizingMask = [.width]
        textView.isVerticallyResizable = true
        textView.isHorizontallyResizable = false
        textView.textContainer?.widthTracksTextView = false
        textView.textContainer?.lineFragmentPadding = 0
        // Rich so attachments and styling survive; pastes are made plain in DeskTextView.
        textView.isRichText = true
        textView.importsGraphics = false
        textView.allowsUndo = true
        textView.usesFontPanel = false
        textView.isAutomaticQuoteSubstitutionEnabled = false
        textView.isAutomaticDashSubstitutionEnabled = false
        textView.isAutomaticSpellingCorrectionEnabled = false
        textView.isAutomaticTextReplacementEnabled = false
        textView.isContinuousSpellCheckingEnabled = false
        textView.drawsBackground = false
        textView.insertionPointColor = leaf
        textView.selectedTextAttributes = [.backgroundColor: leaf.withAlphaComponent(0.2)]
        textView.delegate = self
        textView.textStorage?.delegate = self

        scrollView.postsFrameChangedNotifications = true
        NotificationCenter.default.addObserver(self, selector: #selector(recenter), name: NSView.frameDidChangeNotification, object: scrollView)
        NotificationCenter.default.addObserver(self, selector: #selector(leaving), name: NSApplication.didResignActiveNotification, object: nil)
        NotificationCenter.default.addObserver(self, selector: #selector(closing), name: NSWindow.willCloseNotification, object: nil)
        model.desks.add(self)

        settings.$font.dropFirst().sink { [weak self] _ in Task { @MainActor in self?.restyleAll() } }.store(in: &bag)
        settings.$textSize.dropFirst().sink { [weak self] _ in Task { @MainActor in self?.restyleAll() } }.store(in: &bag)
        settings.$focus.dropFirst().sink { [weak self] _ in Task { @MainActor in self?.render() } }.store(in: &bag)
        settings.$origins.dropFirst().sink { [weak self] _ in Task { @MainActor in self?.render() } }.store(in: &bag)
        settings.$style.dropFirst().sink { [weak self] _ in Task { @MainActor in self?.checkStyle(now: true) } }.store(in: &bag)
        settings.$typewriter.dropFirst().sink { [weak self] on in Task { @MainActor in if on { self?.centreCaret() } } }.store(in: &bag)
        model.$revision.dropFirst().sink { [weak self] _ in Task { @MainActor in self?.adoptIfResting() } }.store(in: &bag)
    }

    // ---- layout ----

    /// Keep the column centred however wide the window is; narrower windows wrap, never clip.
    @objc func recenter() {
        let width = scrollView.contentSize.width
        let column = min(Self.column, max(240, width - 64))
        textView.textContainer?.containerSize = NSSize(width: column, height: .greatestFiniteMagnitude)
        textView.textContainerInset = NSSize(width: max(32, (width - column) / 2), height: 72)
        if settings.typewriter { centreCaret() }
    }

    private var bodyFont: NSFont { Fonts.body(settings.font, size: settings.textSize) }

    private var bodyParagraph: NSParagraphStyle {
        let p = NSMutableParagraphStyle()
        p.lineHeightMultiple = settings.font == .mono ? 1.55 : 1.6
        p.paragraphSpacing = 2
        return p
    }

    private var baseAttributes: [NSAttributedString.Key: Any] {
        [.font: bodyFont, .foregroundColor: ink, .paragraphStyle: bodyParagraph]
    }

    // ---- loading an essay ----

    /// The essay being opened. The text view keeps showing (and [essayId] keeps naming) the previous essay
    /// until the new one is laid out, and can't be typed into meanwhile, so nothing typed during the fetch
    /// is saved under the wrong essay.
    private var opening: String?

    func open(_ essayId: String) async {
        writeNow(finishing: true)
        opening = essayId
        textView.isEditable = false
        await model.open(essayId)
        // Another essay was picked while this one was fetched: that open wins.
        guard opening == essayId else { return }
        let stored = await model.store.page(essayId)
        let spans = await model.store.origins(essayId)
        guard opening == essayId else { return }
        self.essayId = essayId
        show(DeskPage(title: stored?.title ?? "", blocks: stored?.blocks ?? []), spans, keepCaret: false)
        opening = nil
        textView.isEditable = true
        model.openDesk = self
        textView.window?.makeFirstResponder(textView)
    }

    /// Lays [page] out in the text view. [keepCaret] leaves the cursor at the words it was at.
    private func show(_ page: DeskPage, _ spans: [String: [OriginSpan]], keepCaret: Bool) {
        self.page = page
        let (text, marks) = page.layout(spans)
        let doc = NSMutableAttributedString(string: text, attributes: baseAttributes)
        var card = 0
        for (at, unit) in text.utf16.enumerated() where unit == Self.attachmentChar {
            doc.addAttribute(.attachment, value: attachment(for: page.shown[card]), range: NSRange(location: at, length: 1))
            card += 1
        }
        let before = textView.string
        let selection = textView.selectedRange()

        loading = true
        textView.textStorage?.setAttributedString(doc)
        origins = marks
        styleMarkdown(in: NSRange(location: 0, length: doc.length))
        loading = false
        unwritten = false
        // Undoing an edit of the old text would put its characters into the wrong place of this one.
        textView.undoManager?.removeAllActions()
        textView.typingAttributes = baseAttributes

        if keepCaret {
            let start = DeskPage.carry(selection.location, from: before, to: text)
            let end = DeskPage.carry(NSMaxRange(selection), from: before, to: text)
            textView.setSelectedRange(NSRange(location: start, length: max(0, end - start)))
        } else {
            textView.setSelectedRange(NSRange(location: page.title.isEmpty ? 0 : doc.length, length: 0))
        }
        recenter()
        checkStyle(now: true)
        render()
        loadPictures()
    }

    /// News from Notion, the phone or another window reaches the open desk once the pen has rested and
    /// everything typed has been written. While it can't, it is asked again a little later.
    func adoptIfResting() {
        guard let id = essayId, opening == nil else { return }
        adoptTimer?.invalidate()
        adoptTimer = nil
        if unwritten || composing || Date().timeIntervalSince(lastEdit) < AppModel.restBeforeRefresh {
            adoptTimer = Timer.scheduledTimer(withTimeInterval: AppModel.restBeforeRefresh, repeats: false) { [weak self] _ in
                MainActor.assumeIsolated { self?.adoptIfResting() }
            }
            return
        }
        let seen = edits
        Task {
            await model.settle()
            guard let stored = await model.store.page(id), !page.shows(title: stored.title, blocks: stored.blocks) else { return }
            let spans = await model.store.origins(id)
            // A key pressed while the store answered: the next time, then.
            guard id == essayId, opening == nil, edits == seen, !unwritten, !composing else { return }
            show(DeskPage(title: stored.title, blocks: stored.blocks), spans, keepCaret: true)
        }
    }

    // ---- driving the desk (the screenshot run) ----

    /// Puts the caret just after the first [needle], or at the end.
    func placeCaret(after needle: String) {
        let ns = textView.string as NSString
        let r = ns.range(of: needle)
        let at = r.location == NSNotFound ? ns.length : NSMaxRange(r)
        textView.window?.makeFirstResponder(textView)
        textView.setSelectedRange(NSRange(location: at, length: 0))
    }

    /// Types or pastes [text] at the caret through the same path a keyboard or ⌘V takes.
    func insert(_ text: String, pasted: Bool) {
        textView.pasting = pasted
        textView.insertText(text, replacementRange: textView.selectedRange())
        textView.pasting = false
    }

    var focusRange: Range<Int>? {
        guard settings.focus != .off else { return nil }
        let caret = textView.selectedRange().location
        return settings.focus == .sentence ? DeskFocus.sentence(textView.string, caret) : DeskFocus.paragraph(textView.string, caret)
    }

    var styleHitCount: Int { hits.count }
    var pastedCount: Int { origins.filter { $0 == .pasted }.count }

    // ---- writing ----

    @objc private func leaving() { writeNow() }

    @objc private func closing(_ note: Notification) {
        if note.object as? NSWindow === textView.window { writeNow(finishing: true) }
    }

    /// Hands what was typed to the store. Letters an input method is still composing are left out until
    /// they are words; [finishing] (quitting, another essay) takes them as they stand.
    func writeNow(finishing: Bool = false) {
        writeTimer?.invalidate()
        writeTimer = nil
        if finishing && composing {
            textView.inputContext?.discardMarkedText()
            textView.unmarkText()
            unwritten = true
        }
        guard unwritten, let id = essayId else { return }
        var text = textView.string
        var marks = origins
        if composing {
            let marked = textView.markedRange()
            text = (text as NSString).replacingCharacters(in: marked, with: "")
            if NSMaxRange(marked) <= marks.count { marks.removeSubrange(marked.location..<NSMaxRange(marked)) }
            waitToWrite()
        } else {
            unwritten = false
        }
        unwrittenSince = Date()
        // Can't be nil: a card can't be typed over, pasted or deleted. Were it so, the words stay on the page.
        guard let write = page.take(text, origins: marks) else { return assertionFailure("the page lost a card") }
        model.wrote(id, write)
    }

    private func waitToWrite() {
        writeTimer?.invalidate()
        writeTimer = Timer.scheduledTimer(withTimeInterval: Self.writeAfter, repeats: false) { [weak self] _ in
            MainActor.assumeIsolated { self?.writeNow() }
        }
    }

    // ---- NSTextViewDelegate ----

    /// A shown block can't be typed over or deleted from the desk; it is changed in Notion or on the phone.
    /// The form for several ranges, so that a column selection or replacing in many places is covered too.
    func textView(_ textView: NSTextView, shouldChangeTextInRanges ranges: [NSValue], replacementStrings: [String]?) -> Bool {
        let ns = textView.string as NSString
        for range in ranges.map(\.rangeValue) where range.length > 0 {
            for i in range.location..<min(NSMaxRange(range), ns.length) where ns.character(at: i) == Self.attachmentChar {
                NSSound.beep()
                return false
            }
        }
        return replacementStrings?.contains { $0.utf16.contains(Self.attachmentChar) } != true
    }

    func textDidChange(_ notification: Notification) {
        guard !loading else { return }
        let now = Date()
        if !unwritten { unwrittenSince = now }
        unwritten = true
        lastEdit = now
        model.lastEdit = now
        if !composing, now.timeIntervalSince(unwrittenSince) > Self.writeAtLeastEvery { writeNow() } else { waitToWrite() }
        checkStyle(now: false)
    }

    func textViewDidChangeSelection(_ notification: Notification) {
        guard !loading else { return }
        render()
        if settings.typewriter { centreCaret() }
    }

    // ---- NSTextStorageDelegate: origins and Markdown styling ----

    nonisolated func textStorage(_ textStorage: NSTextStorage, didProcessEditing editedMask: NSTextStorageEditActions, range editedRange: NSRange, changeInLength delta: Int) {
        guard editedMask.contains(.editedCharacters) else { return }
        MainActor.assumeIsolated {
            guard !loading else { return }
            edits += 1
            // 来源: the inserted characters are pasted or typed; what they replaced goes.
            let oldLength = editedRange.length - delta
            let from = min(editedRange.location, origins.count)
            let to = min(from + max(0, oldLength), origins.count)
            let mark: Origin = textView.pasting ? .pasted : .typed
            origins.replaceSubrange(from..<to, with: Array(repeating: mark, count: editedRange.length))
            if origins.count != textStorage.length {
                origins = Array(origins.prefix(textStorage.length)) + Array(repeating: .typed, count: max(0, textStorage.length - origins.count))
            }
            styleMarkdown(in: editedRange)
        }
    }

    /// Heading sizes, quiet Markdown markers and the big title line, for the paragraphs touching [range].
    private func styleMarkdown(in range: NSRange) {
        guard let storage = textView.textStorage else { return }
        let ns = storage.string as NSString
        guard ns.length > 0 else { return }
        let whole = ns.paragraphRange(for: NSRange(location: min(range.location, ns.length), length: min(range.length, ns.length - min(range.location, ns.length))))
        let size = settings.textSize
        var location = whole.location
        while location < NSMaxRange(whole) {
            let para = ns.paragraphRange(for: NSRange(location: location, length: 0))
            let line = ns.substring(with: para)
            var font = bodyFont
            var marker = 0
            if para.location == 0 {
                font = Fonts.body(settings.font, size: size * 1.65, bold: true)
            } else if let level = Self.headingLevel(line) {
                font = Fonts.body(settings.font, size: size * [1.45, 1.25, 1.1][level - 1], bold: true)
                marker = level + 1
            } else if line.hasPrefix("- ") || line.hasPrefix("* ") || line.hasPrefix("+ ") || line.hasPrefix("> ") {
                marker = 2
            } else if let n = Self.numberMarker(line) {
                marker = n
            }
            // Attachments keep their own attributes apart from the paragraph style.
            storage.addAttribute(.paragraphStyle, value: bodyParagraph, range: para)
            storage.enumerateAttribute(.attachment, in: para) { value, sub, _ in
                if value == nil {
                    storage.addAttributes([.font: font, .foregroundColor: ink], range: sub)
                }
            }
            if marker > 0, marker <= para.length {
                storage.addAttribute(.foregroundColor, value: quiet, range: NSRange(location: para.location, length: marker))
            }
            location = NSMaxRange(para)
            if para.length == 0 { break }
        }
    }

    static func headingLevel(_ line: String) -> Int? {
        for level in (1...3).reversed() where line.hasPrefix(String(repeating: "#", count: level) + " ") { return level }
        return nil
    }

    static func numberMarker(_ line: String) -> Int? {
        let digits = line.prefix(while: { $0.isASCII && $0.isNumber })
        guard (1...3).contains(digits.count) else { return nil }
        let rest = line.dropFirst(digits.count)
        guard rest.hasPrefix(". ") || rest.hasPrefix(") ") else { return nil }
        return digits.count + 2
    }

    private func restyleAll() {
        guard let storage = textView.textStorage else { return }
        loading = true
        storage.beginEditing()
        storage.addAttributes([.font: bodyFont, .paragraphStyle: bodyParagraph], range: NSRange(location: 0, length: storage.length))
        styleMarkdown(in: NSRange(location: 0, length: storage.length))
        storage.endEditing()
        loading = false
        textView.typingAttributes = baseAttributes
        render()
    }

    // ---- 文风 ----

    /// Style marks are worked out off the main thread, a beat after typing.
    private func checkStyle(now: Bool) {
        styleTask?.cancel()
        guard settings.style else {
            hits = []
            render()
            return
        }
        let text = textView.string
        styleTask = Task { [weak self] in
            if !now { try? await Task.sleep(nanoseconds: 150_000_000) }
            if Task.isCancelled { return }
            let found = await Task.detached(priority: .userInitiated) { DeskStyle.check(text, Set(StyleRule.allCases)) }.value
            guard let self, !Task.isCancelled, self.textView.string == text else { return }
            self.hits = found
            self.render()
        }
    }

    // ---- rendering attributes: 专注, 来源, 文风 ----

    /// Everything that only changes colour. Rendering attributes repaint the viewport and never touch the
    /// storage, so the cost doesn't grow with the essay.
    func render() {
        guard let layout = textView.textLayoutManager, let content = layout.textContentManager else { return }
        let whole = content.documentRange
        layout.removeRenderingAttribute(.foregroundColor, for: whole)
        layout.removeRenderingAttribute(.backgroundColor, for: whole)
        let length = (textView.string as NSString).length

        var focus: Range<Int>?
        if settings.focus != .off {
            let caret = textView.selectedRange().location
            let text = textView.string
            focus = settings.focus == .sentence ? DeskFocus.sentence(text, caret) : DeskFocus.paragraph(text, caret)
        }
        let dim: CGFloat = 0.28
        if focus != nil { layout.addRenderingAttribute(.foregroundColor, value: ink.faded(dim), for: whole) }

        // Pasted words keep their colour; outside the focus they fade like everything else.
        var pastedRuns: [Range<Int>] = []
        if settings.origins {
            var k = 0
            let n = min(origins.count, length)
            while k < n {
                guard origins[k] == .pasted else { k += 1; continue }
                var e = k
                while e < n, origins[e] == .pasted { e += 1 }
                pastedRuns.append(k..<e)
                k = e
            }
        }
        if let focus, !focus.isEmpty {
            add(layout, content, .foregroundColor, ink, focus)
            for run in pastedRuns {
                let inside = max(run.lowerBound, focus.lowerBound)..<max(max(run.lowerBound, focus.lowerBound), min(run.upperBound, focus.upperBound))
                if inside.isEmpty {
                    add(layout, content, .foregroundColor, pasted.faded(dim), run)
                } else {
                    if run.lowerBound < inside.lowerBound { add(layout, content, .foregroundColor, pasted.faded(dim), run.lowerBound..<inside.lowerBound) }
                    add(layout, content, .foregroundColor, pasted, inside)
                    if inside.upperBound < run.upperBound { add(layout, content, .foregroundColor, pasted.faded(dim), inside.upperBound..<run.upperBound) }
                }
            }
        } else {
            for run in pastedRuns { add(layout, content, .foregroundColor, pasted, run) }
        }
        if settings.style {
            for hit in hits where hit.end <= length { add(layout, content, .backgroundColor, styleMark, hit.start..<hit.end) }
        }
        // TextKit 2 keeps line fragments as drawn, and neither invalidateLayout nor needsDisplay makes NSTextView
        // pick up new rendering attributes (checked on macOS with the --shots run). What does is the storage
        // announcing an attribute edit, as a font change does. It changes nothing in the text, is ignored by
        // the storage delegate (no characters edited), happens on the next turn of the run loop so it never
        // lands inside an edit, and is skipped when nothing that colours the page moved.
        let look = Look(text: length, focus: focus, pasted: pastedRuns, hits: settings.style ? hits.map { $0.start..<$0.end } : [], dark: textView.effectiveAppearance.name)
        if look != lastLook {
            lastLook = look
            if !repaintQueued {
                repaintQueued = true
                Task { @MainActor [weak self] in self?.repaint() }
            }
        }
    }

    private var repaintQueued = false

    private func repaint() {
        repaintQueued = false
        guard let storage = textView.textStorage, storage.length > 0 else { return }
        // Not in the middle of a composition; the words coming in ask for the next one.
        if composing { lastLook = nil; return }
        let selection = textView.selectedRanges
        let was = loading
        loading = true
        storage.beginEditing()
        storage.edited(.editedAttributes, range: NSRange(location: 0, length: storage.length), changeInLength: 0)
        storage.endEditing()
        loading = was
        textView.selectedRanges = selection
    }

    private struct Look: Equatable {
        var text: Int
        var focus: Range<Int>?
        var pasted: [Range<Int>]
        var hits: [Range<Int>]
        var dark: NSAppearance.Name
    }

    private var lastLook: Look?

    private func add(_ layout: NSTextLayoutManager, _ content: NSTextContentManager, _ key: NSAttributedString.Key, _ value: Any, _ r: Range<Int>) {
        guard let start = content.location(content.documentRange.location, offsetBy: r.lowerBound),
              let end = content.location(start, offsetBy: r.count),
              let range = NSTextRange(location: start, end: end) else { return }
        layout.addRenderingAttribute(key, value: value, for: range)
    }

    /// 打字机: the line being written stays a little above the middle of the window.
    func centreCaret() {
        guard let layout = textView.textLayoutManager, let content = layout.textContentManager else { return }
        let caret = textView.selectedRange().location
        guard let start = content.location(content.documentRange.location, offsetBy: caret) else { return }
        var lineRect: CGRect?
        layout.enumerateTextSegments(in: NSTextRange(location: start), type: .selection, options: []) { _, rect, _, _ in
            lineRect = rect
            return false
        }
        guard let rect = lineRect else { return }
        let visible = scrollView.contentView.bounds.height
        let y = rect.midY + textView.textContainerInset.height - visible * 0.45
        scrollView.contentView.scroll(to: NSPoint(x: 0, y: max(0, y)))
        scrollView.reflectScrolledClipView(scrollView.contentView)
    }

    // ---- shown blocks ----

    private func attachment(for block: Block) -> NSTextAttachment {
        let a = NSTextAttachment()
        a.image = ShownCard.image(for: block, width: min(Self.column, max(240, scrollView.contentSize.width - 64)))
        if let image = a.image { a.bounds = CGRect(origin: .zero, size: image.size) }
        return a
    }

    /// Photos are drawn once Notion's signed URL has been read (they expire after an hour, so a failure just
    /// leaves the card).
    private func loadPictures() {
        guard let id = essayId else { return }
        for block in page.shown where block.type == "image" {
            guard let s = block.url, let url = URL(string: s) else { continue }
            Task { [weak self] in
                guard let answer = try? await URLSession.shared.data(from: url), let image = NSImage(data: answer.0) else { return }
                guard let self, self.essayId == id else { return }
                self.place(image, for: block)
            }
        }
    }

    private func place(_ image: NSImage, for block: Block) {
        guard let k = page.shown.firstIndex(where: { $0.id == block.id }), let storage = textView.textStorage else { return }
        let ns = storage.string as NSString
        var seen = -1
        for i in 0..<ns.length where ns.character(at: i) == Self.attachmentChar {
            seen += 1
            guard seen == k else { continue }
            let a = NSTextAttachment()
            a.image = ShownCard.photo(image, caption: block.text, width: min(Self.column, max(240, scrollView.contentSize.width - 64)))
            if let img = a.image { a.bounds = CGRect(origin: .zero, size: img.size) }
            loading = true
            storage.addAttribute(.attachment, value: a, range: NSRange(location: i, length: 1))
            loading = false
            return
        }
    }
}

private extension NSColor {
    /// Fainter, and still the light or dark kind by itself: withAlphaComponent settles on whichever is
    /// current when it is called, which left black words on the dark page.
    func faded(_ alpha: CGFloat) -> NSColor {
        NSColor(name: nil) { appearance in
            var out = self
            appearance.performAsCurrentDrawingAppearance { out = self.usingColorSpace(.sRGB)?.withAlphaComponent(alpha) ?? self.withAlphaComponent(alpha) }
            return out
        }
    }
}

/// Cards drawn for the blocks the desk shows but doesn't edit.
enum ShownCard {
    static func label(for block: Block) -> (String, String) {
        switch block.type {
        case "image": return ("照片", block.text)
        case "file", "pdf", "video", "audio": return ("文件", block.text)
        case Block.divider: return ("", "")
        case "synced_block": return ("同步的涂鸦", "")
        case "table_of_contents": return ("目录", "")
        default:
            if NotionJSON.textTypes.contains(block.type) { return ("在 Notion 里改", block.text) }
            return ("Leaf 先不改它", block.type)
        }
    }

    static func image(for block: Block, width: CGFloat) -> NSImage {
        if block.type == Block.divider {
            return NSImage(size: NSSize(width: width, height: 24), flipped: false) { rect in
                NSColor.separatorColor.setFill()
                NSRect(x: rect.midX - 40, y: rect.midY, width: 80, height: 1).fill()
                return true
            }
        }
        let (kind, detail) = label(for: block)
        let height: CGFloat = detail.isEmpty ? 40 : 56
        return NSImage(size: NSSize(width: width, height: height), flipped: true) { rect in
            let card = NSBezierPath(roundedRect: rect.insetBy(dx: 0.5, dy: 4.5), xRadius: 10, yRadius: 10)
            NSColor.quaternaryLabelColor.withAlphaComponent(0.12).setFill()
            card.fill()
            let small: [NSAttributedString.Key: Any] = [.font: NSFont.systemFont(ofSize: 11, weight: .medium), .foregroundColor: NSColor.secondaryLabelColor]
            (kind as NSString).draw(at: NSPoint(x: 14, y: 11), withAttributes: small)
            if !detail.isEmpty {
                let p = NSMutableParagraphStyle()
                p.lineBreakMode = .byTruncatingTail
                let body: [NSAttributedString.Key: Any] = [.font: NSFont.systemFont(ofSize: 13), .foregroundColor: NSColor.labelColor, .paragraphStyle: p]
                (detail.replacingOccurrences(of: "\n", with: " ") as NSString).draw(in: NSRect(x: 14, y: 28, width: rect.width - 28, height: 18), withAttributes: body)
            }
            return true
        }
    }

    static func photo(_ image: NSImage, caption: String, width: CGFloat) -> NSImage {
        let scale = min(1, width / max(1, image.size.width))
        var size = NSSize(width: image.size.width * scale, height: image.size.height * scale)
        if size.height > 420 { size = NSSize(width: size.width * 420 / size.height, height: 420) }
        let captionHeight: CGFloat = caption.isEmpty ? 0 : 26
        return NSImage(size: NSSize(width: width, height: size.height + captionHeight + 8), flipped: true) { rect in
            let frame = NSRect(x: (rect.width - size.width) / 2, y: 4, width: size.width, height: size.height)
            NSBezierPath(roundedRect: frame, xRadius: 8, yRadius: 8).addClip()
            image.draw(in: frame)
            NSGraphicsContext.current?.cgContext.resetClip()
            if !caption.isEmpty {
                let p = NSMutableParagraphStyle()
                p.alignment = .center
                (caption as NSString).draw(in: NSRect(x: 0, y: size.height + 10, width: rect.width, height: 18), withAttributes: [.font: NSFont.systemFont(ofSize: 12), .foregroundColor: NSColor.secondaryLabelColor, .paragraphStyle: p])
            }
            return true
        }
    }
}
