package com.cairnlabs.core.smart.photo

/**
 * CLIP's byte-pair tokenizer (OpenAI CLIP's `SimpleTokenizer`, MIT; as open_clip ships it), for the words typed into
 * photo search. [merges] are the lines of `bpe_simple_vocab_16e6.txt` after its first. Only the search text passes
 * through here, never anything read from the vault. Thread-safe after construction.
 */
class ClipTokenizer(merges: List<String>) {
    private val byteChar: CharArray = bytesToUnicode()
    private val ranks = HashMap<Pair<String, String>, Int>(MERGE_COUNT * 2)
    private val encoder = HashMap<String, Int>(VOCAB_SIZE * 2)
    private val cache = HashMap<String, List<String>>()
    private val guard = com.cairnlabs.core.crypto.UseGuard()

    init {
        val used = merges.take(MERGE_COUNT).map { line -> line.split(' ').let { it[0] to it[1] } }
        require(used.size == MERGE_COUNT) { "the merges file is cut short" }
        var id = 0
        // In bytes_to_unicode's own order (printable bytes first), as CLIP's vocabulary is.
        val ordered = vocabOrder()
        for (c in ordered) encoder[c.toString()] = id++
        for (c in ordered) encoder["$c</w>"] = id++
        for ((i, m) in used.withIndex()) {
            ranks[m] = i
            encoder[m.first + m.second] = id++
        }
        encoder[SOT_TEXT] = id++
        encoder[EOT_TEXT] = id++
        check(id == VOCAB_SIZE)
    }

    /** [text] as the model's input: start, the tokens (at most 75), end, then zeros to [CONTEXT]. */
    fun encode(text: String): IntArray {
        val ids = ArrayList<Int>()
        val clean = text.replace(SPACES, " ").trim().lowercase()
        for (m in PATTERN.findAll(clean)) {
            val word = m.value.encodeToByteArray().map { byteChar[it.toInt() and 0xFF] }.joinToString("")
            for (piece in bpe(word)) encoder[piece]?.let(ids::add)
        }
        val out = IntArray(CONTEXT)
        out[0] = SOT
        val n = minOf(ids.size, CONTEXT - 2)
        for (i in 0 until n) out[1 + i] = ids[i]
        out[1 + n] = EOT
        return out
    }

    private fun bpe(token: String): List<String> = guard.exclusive { cache[token] }
        ?: run {
            var word: List<String> = token.dropLast(1).map { it.toString() } + (token.last() + "</w>")
            while (word.size > 1) {
                var best: Pair<String, String>? = null
                var bestRank = Int.MAX_VALUE
                for (i in 0 until word.size - 1) {
                    val r = ranks[word[i] to word[i + 1]] ?: continue
                    if (r < bestRank) { bestRank = r; best = word[i] to word[i + 1] }
                }
                if (best == null) break
                val next = ArrayList<String>(word.size)
                var i = 0
                while (i < word.size) {
                    if (i < word.size - 1 && word[i] == best.first && word[i + 1] == best.second) {
                        next += best.first + best.second
                        i += 2
                    } else {
                        next += word[i]
                        i++
                    }
                }
                word = next
            }
            guard.exclusive { if (cache.size < 4096) cache[token] = word }
            word
        }

    companion object {
        const val CONTEXT = 77
        const val VOCAB_SIZE = 49408
        const val MERGE_COUNT = 49152 - 256 - 2
        const val SOT = 49406
        const val EOT = 49407
        private const val SOT_TEXT = "<|startoftext|>"
        private const val EOT_TEXT = "<|endoftext|>"
        private val SPACES = Regex("\\s+")
        private val PATTERN = Regex("<\\|startoftext\\|>|<\\|endoftext\\|>|'s|'t|'re|'ve|'m|'ll|'d|[\\p{L}]+|[\\p{N}]|[^\\s\\p{L}\\p{N}]+")

        /** The 256 byte characters in the order CLIP's vocabulary lists them. */
        private fun vocabOrder(): List<Char> {
            val bs = ArrayList<Int>()
            bs += ('!'.code..'~'.code)
            bs += ('¡'.code..'¬'.code)
            bs += ('®'.code..'ÿ'.code)
            val cs = ArrayList(bs)
            var n = 0
            for (b in 0 until 256) if (b !in bs) { cs += 256 + n; n++ }
            return cs.map { it.toChar() }
        }

        /** GPT-2's map from each byte to a printable character. */
        private fun bytesToUnicode(): CharArray {
            val bs = ArrayList<Int>()
            bs += ('!'.code..'~'.code)
            bs += ('¡'.code..'¬'.code)
            bs += ('®'.code..'ÿ'.code)
            val cs = ArrayList(bs)
            var n = 0
            for (b in 0 until 256) if (b !in bs) { bs += b; cs += 256 + n; n++ }
            val out = CharArray(256)
            for (i in bs.indices) out[bs[i]] = cs[i].toChar()
            return out
        }
    }
}
