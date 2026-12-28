import Foundation

/// What the desk hands to the store after the pen rested. [base] is what the desk had been showing, so the
/// store can tell the writer's changes from ones the desk only hasn't heard of yet.
public struct DeskWrite: Equatable, Sendable {
    /// Nil when the title wasn't touched.
    public var title: String?
    public var blocks: [Block]
    public var base: [Block]
    public var gone: Set<String>
    public var origins: [String: [OriginSpan]]
}

/// One essay as the desk's single text: the title on the first line, then runs of text blocks as Markdown,
/// with one [card] character for every block that is only shown. Laying it out and reading it back live
/// here, away from the text view, so that they are each other's exact inverse and can be tested.
public struct DeskPage: Sendable {
    /// U+FFFC, the character AppKit gives an attachment.
    public static let card: UInt16 = 0xFFFC

    public private(set) var title: String
    /// Slot k is the run before shown block k; the last slot follows the last shown block.
    public private(set) var runs: [[Block]] = [[]]
    public private(set) var shown: [Block] = []
    /// Each slot's Markdown as last written.
    private var written: [String]

    public init(title: String, blocks: [Block]) {
        // The title is one line here, whatever Notion holds; it is only written back when edited.
        self.title = Self.line(title)
        for block in blocks {
            if DeskText.editable(block) {
                runs[runs.count - 1].append(block)
            } else {
                shown.append(block)
                runs.append([])
            }
        }
        written = runs.map { DeskText.render($0).text }
    }

    static func line(_ title: String) -> String {
        String(decoding: title.utf16.map { [0x0A, 0x0D, 0x2028, 0x2029, card].contains($0) ? Ch.space : $0 }, as: UTF16.self)
            .trimmingCharacters(in: .whitespaces)
    }

    public var blocks: [Block] {
        runs.indices.flatMap { k in runs[k] + (k < shown.count ? [shown[k]] : []) }
    }

    /// The whole text, and where each character came from. A blank line parts the title, the runs and the
    /// cards; the last slot always has one, so there is somewhere to go on writing.
    public func layout(_ spans: [String: [OriginSpan]]) -> (text: String, origins: [Origin]) {
        var out = title.u16
        var marks = [Origin](repeating: .typed, count: out.count)
        func add(_ units: U16, _ origins: [Origin]? = nil) {
            out += units
            marks += origins ?? [Origin](repeating: .typed, count: units.count)
        }
        let gap: U16 = [Ch.newline, Ch.newline]
        for k in runs.indices {
            let run = DeskText.render(runs[k])
            if !run.text.isEmpty || k == shown.count {
                add(gap)
                let units = run.text.u16
                add(units, DeskOrigins.lay(units.count, run.starts, runs[k].map { spans[$0.id] ?? [] }))
            }
            if k < shown.count { add(gap + [Self.card]) }
        }
        return (string(out), marks)
    }

    /// The text back as a title and one Markdown text per slot, with where each starts.
    static func split(_ t: U16) -> (title: String, slots: [(text: String, start: Int)]) {
        var end = 0
        // A card pulled up onto the title's line still ends the title.
        while end < t.count, t[end] != Ch.newline, t[end] != card { end += 1 }
        var slots: [(String, Int)] = []
        var start = end
        func close(_ upTo: Int, last: Bool) {
            var a = start
            var b = upTo
            // Only the blank line [layout] put there: any further breaks are the page's own empty paragraphs.
            for _ in 0..<2 where a < b && t[a] == Ch.newline { a += 1 }
            if !last { for _ in 0..<2 where b > a && t[b - 1] == Ch.newline { b -= 1 } }
            slots.append((string(t[a..<b]), a))
        }
        for i in end..<max(end, t.count) where t[i] == card {
            close(i, last: false)
            start = i + 1
        }
        close(t.count, last: true)
        return (line(string(t[0..<end])), slots)
    }

    /// Takes in the text as it now stands; nil when the desk can't have come to it from this page.
    public mutating func take(_ text: String, origins: [Origin], newId: () -> String = { UUID().uuidString.lowercased() }) -> DeskWrite? {
        let (newTitle, slots) = Self.split(text.u16)
        guard slots.count == runs.count else { return nil }
        let base = blocks
        var gone = Set<String>()
        for k in slots.indices where slots[k].text != written[k] {
            let (now, removed) = DeskText.update(runs[k], slots[k].text, newId: newId)
            runs[k] = now
            written[k] = slots[k].text
            gone.formUnion(removed)
        }
        // Marks follow the blocks: each block's words keep the origins of the characters they came from.
        var marks: [String: [OriginSpan]] = [:]
        for k in slots.indices {
            for (line, block) in zip(DeskText.parse(slots[k].text), runs[k].filter { !DeskText.blank($0) }) {
                marks[block.id] = DeskOrigins.spans(origins, slots[k].start + line.textStart, line.text.utf16.count)
            }
        }
        defer { title = newTitle }
        return DeskWrite(title: newTitle == title ? nil : newTitle, blocks: blocks, base: base, gone: gone, origins: marks)
    }

    /// Where a position in [old] is in [new]: news that came in above the cursor must not leave it, and the
    /// next words, in another paragraph.
    public static func carry(_ position: Int, from old: String, to new: String) -> Int {
        let a = old.u16
        let b = new.u16
        let (p, s) = DeskOrigins.commonEnds(a, b)
        if position <= p { return position }
        if position >= a.count - s { return min(b.count, max(p, position + b.count - a.count)) }
        return min(position, b.count - s)
    }

    /// Whether the store holds the same words. Where a block lives in Notion (its id, a freshly signed URL)
    /// is not news for the writer.
    public func shows(title: String, blocks other: [Block]) -> Bool {
        let mine = blocks
        return self.title == Self.line(title) && mine.count == other.count && zip(mine, other).allSatisfy { $0.id == $1.id && $0.sameContent($1) }
    }
}
