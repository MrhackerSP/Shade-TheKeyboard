package com.shade.keyboard

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import com.shade.keyboard.engine.CandidateRanker
import com.shade.keyboard.engine.GrammarEngine
import com.shade.keyboard.engine.HeuristicSuggestionEngine
import com.shade.keyboard.ai.NeuralPredictionEngine
import com.shade.keyboard.engine.RankingFeatureExtractor
import com.shade.keyboard.motion.ShadeMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class SuggestionPipeline(private val svc: ShadeService) {
    private fun isWordChar(c: Char): Boolean {
        if (c.isLetterOrDigit() || c == '\'' || c == '-') return true
        val t = Character.getType(c)
        return t == Character.NON_SPACING_MARK.toInt() || t == Character.COMBINING_SPACING_MARK.toInt()
    }

    private fun isLearnableWord(s: String): Boolean =
        s.length in 1..30 && s.any { it.isLetter() } &&
            !s.any { it.isWhitespace() } && s.all { isWordChar(it) }

    /** Standard DP edit distance (insert/delete/substitute) — small inputs only. */
    private fun levDistance(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val cur = dp[j]
                dp[j] = minOf(
                    dp[j] + 1,
                    dp[j - 1] + 1,
                    prev + if (a[i - 1] == b[j - 1]) 0 else 1
                )
                prev = cur
            }
        }
        return dp[b.length]
    }

    internal fun learnedRankCandidates(
        candidates: List<String>,
        typedPrefix: String,
        contextWords: List<String>
    ): List<String> { with(svc) {
        val scorer = rankingScorer ?: return candidates
        if (candidates.size <= 1) return candidates
        val prev1 = contextWords.lastOrNull()
        val modelWeight = if (dictIds().split(',').firstOrNull()?.trim()?.equals("en", ignoreCase = true) == true) 0.70f else 0.50f
        val ranked = candidates.take(12).mapIndexed { index, candidate ->
            val base = 1f / (index + 1)
            val features = RankingFeatureExtractor.extract(
                candidate = candidate,
                typedWord = typedPrefix,
                typeCode = RankingFeatureExtractor.TYPE_WORD,
                userUnigramCount = userWordMemory.count(candidate),
                // x[47] folds session AND persistent bigram evidence: the model's
                // personal-bigram input used to be session-only, discarding every
                // (prev → word) pair typed before this session.
                userBigramCount = sessionBigramBoost.bigramCount(prev1, candidate) +
                    dict.persistentBigramCount(prev1, candidate)
            )
            candidate to (base to features)
        }
        val batchScores = runCatching {
            scorer.scoreBatch(ranked.map { it.second.second })
        }.getOrElse {
            FloatArray(ranked.size) { idx -> runCatching { scorer.score(ranked[idx].second.second) }.getOrDefault(0f) }
        }
        val newRankedFeatures = HashMap<String, FloatArray>(ranked.size)
        val newRawScores = HashMap<String, Float>(ranked.size)
        val newLearnedScores = HashMap<String, Float>(ranked.size)
        val rescored = ranked.mapIndexed { index, item ->
            val candidate = item.first
            val features = item.second.second
            val base = item.second.first
            val learnedBoost = adaptiveWordMemory.score(candidate) * 0.10f + appContextModel.score(candidate) * 0.08f
            val sessionBoost = sessionBigramBoost.score(candidate) * 0.06f +
                sessionBigramBoost.bigramScore(contextWords.lastOrNull(), candidate) * 0.04f
            val adapted = onlineRankerTrainer.score(features)
            val raw = batchScores.getOrElse(index) { 0f }
            val calibrated = confidenceCalibrator.calibrated(raw)
            val modelScore = calibrated * 0.7f + adapted * 0.3f
            newRankedFeatures[candidate] = features
            newRawScores[candidate] = raw
            val combined = (1f - modelWeight) * base + modelWeight * modelScore + learnedBoost + sessionBoost
            newLearnedScores[candidate.lowercase()] = combined
            candidate to combined
        }
        // Atomic reference swap: clear()+putAll() on the LIVE map exposed an empty
        // window to Main-thread pickSuggestion (positive features lost, acceptance
        // training silently skipped).
        lastRankedFeatures = newRankedFeatures
        lastRawRankerScores = newRawScores
        lastLearnedScores = newLearnedScores
        return rescored.sortedByDescending { it.second }.map { it.first } + candidates.drop(12)
    }}

    /** One in-flight engine reload at a time: without this guard every keystroke
     *  during a multi-second load launched ANOTHER concurrent reload of the same
     *  engine (neuralLocale only updates after the load completes). */
    @Volatile private var neuralReloadTarget: String? = null

    private fun ensureNeuralLocale(desired: String) { with(svc) {
        if (neuralLocale == desired || neuralReloadTarget == desired) return
        neuralReloadTarget = desired
        scope.launch(Dispatchers.Default) {
            try { reloadNeuralEngine(desired) } finally { neuralReloadTarget = null }
        }
    }}

    private fun ensureFinalShownFeatures(
        shown: List<String>,
        prefix: String,
        prev1: String?
    ) { with(svc) {
        val missing = shown.take(3).filter { it.isNotEmpty() && !lastRankedFeatures.containsKey(it) }
        if (missing.isEmpty()) return@with
        val addF = HashMap<String, FloatArray>(missing.size)
        val addS = HashMap<String, Float>(missing.size)
        for (word in missing) {
            val features = RankingFeatureExtractor.extract(
                candidate = word,
                typedWord = prefix,
                typeCode = RankingFeatureExtractor.TYPE_WORD,
                userUnigramCount = userWordMemory.count(word),
                userBigramCount = sessionBigramBoost.bigramCount(prev1, word) +
                    dict.persistentBigramCount(prev1, word)
            )
            addF[word] = features
            addS[word] = runCatching { rankingScorer?.score(features) ?: 0f }.getOrDefault(0f)
        }
        // Copy-on-write: a published map is never mutated in place.
        lastRankedFeatures = lastRankedFeatures + addF
        lastRawRankerScores = lastRawRankerScores + addS
    }}

    internal fun updateSuggestions() { with(svc) {
        if (!svc.slotsReady()) return
        suggestJob?.cancel()
        suggestDebounceJob?.cancel()
        if (suggestionsOn == false || suggestionsAllowed == false) {
            setCandidates(emptyList())
            return
        }
        if (!FieldTypeDetector.shouldShowSuggestions(currentFieldType)) {
            setCandidates(emptyList())
            return
        }
        val typedWord: String
        val composingActive = composing.isNotEmpty()
        if (composingActive) {
            typedWord = composing.toString()
        } else if (canCompose == false && suggestionsAllowed) {
            typedWord = currentTypedWordFromField()
        } else {
            typedWord = ""
        }
        val beforeCursor = currentInputConnection?.getTextBeforeCursor(50, 0)?.toString() ?: ""
        val urlDetection = UrlEmailDetector.detect(typedWord, beforeCursor)
        if (UrlEmailDetector.suppressSuggestions(urlDetection)) {
            setCandidates(emptyList())
            return
        }
        if (typedWord.isEmpty()) {
            val contextWords = contextWordsExcluding("")
            val desiredLocale = desiredNeuralLocale(contextWords)
            ensureNeuralLocale(desiredLocale)
            val prev1 = contextWords.lastOrNull()
            val prev2 = contextWords.dropLast(1).lastOrNull()
            val context = neuralContext("")
            suggestDebounceJob = scope.launch {
                delay(ShadeService.SUGGEST_DEBOUNCE_MS)
                if (!isActive) return@launch
                suggestJob = scope.launch(Dispatchers.Default) {
                    // Keep the model's probabilities: the merge below used to re-score this list by
                    // position (1, 1/2, 1/4...), so a 0.8 top word and a flat 0.12/0.11/0.10 tie
                    // looked identical and the neural weight (0.65) was spent on rank alone.
                    val neuralNext = withContext(Dispatchers.Default) {
                        if (phraseSuggestionsOn) {
                            (neural as? NeuralPredictionEngine)
                                ?.predictNextBeam(context, null, 8)
                                .orEmpty()
                        } else {
                            neural
                                ?.predictNext(context, null, 6)
                                .orEmpty()
                        }
                    }
                    val dictionaryNext = prev1
                        ?.let { dict.predictNext(prev2, it, 8) }
                        .orEmpty()
                    val smartNext = HeuristicSuggestionEngine.smart(contextWords, null, 12)
                    val trigramNext = HeuristicSuggestionEngine.trigram(contextWords, null, 8)
                    val phraseNext = HeuristicSuggestionEngine.phrase(prev1, 6)
                    val grammarNext = GrammarEngine.predictNext(contextWords, 6)
                    // Personalization sources for the next-word pool: per-app
                    // vocabulary and the user's learned words — this path had no
                    // personalization at all before.
                    val personalNext = (
                        perAppVocabSnapshot.topWords().take(3) + userWordMemory.topWords(3)
                        ).distinct()
                    val merged = CandidateRanker.mergeNextWordScored(
                        neural = neuralNext,
                        heuristics = CandidateRanker.scoredByPosition(smartNext) +
                            CandidateRanker.scoredByPosition(trigramNext) +
                            CandidateRanker.scoredByPosition(grammarNext) +
                            CandidateRanker.scoredByPosition(phraseNext) +
                            CandidateRanker.scoredByPosition(personalNext),
                        dictionary = CandidateRanker.scoredByPosition(dictionaryNext),
                        // Widen the pool: the old cut to 3 ran BEFORE the learned
                        // rerank, so personal/per-app/session boosts could only
                        // reorder 3 words. Rescore ~10, then take 3 below.
                        limit = 10
                    )
                    // Rejection + offensive filters BEFORE the rescore, so a word
                    // the user removed can't win the learned rerank.
                    val filtered = rejectionTracker.filter(filterOffensive(merged))
                    val learned = safeSuggestion(filtered) {
                        withContext(Dispatchers.Default) {
                            learnedRankCandidates(
                                candidates = filtered,
                                typedPrefix = "",
                                contextWords = contextWords
                            )
                        }
                    }
                    val finalMerged = (learned.ifEmpty { filtered }).take(3)
                    val list: List<String> = when {
                        finalMerged.isNotEmpty() -> centerBest(filterOffensive(finalMerged))
                        atSentenceEndBeforeCursor() && isEnglishLocale() -> listOf("The", "I", "I'm")
                        else -> emptyList()
                    }
                    withContext(Dispatchers.Main.immediate) { setCandidates(list) }
                }
            }
            return
        }
        val prefix = typedWord
        val contextWords = contextWordsExcluding(typedWord)
        val desiredLocale = desiredNeuralLocale(contextWords)
        ensureNeuralLocale(desiredLocale)
        val prev1 = contextWords.lastOrNull()
        val prev2 = contextWords.dropLast(1).lastOrNull()
        val touches = if (composingActive) touchTrace.last(touchTrace.size()) else emptyList()
        val layout = kbKeyLayout()
        val neuralCtx = neuralContext(typedWord)
        // Cache probe BEFORE the debounce: a repeated context (or a quick
        // backspace-retype) hits the memoized list instantly instead of waiting
        // out the 32ms debounce + full pipeline latency.
        com.shade.keyboard.engine.SuggestionCache.salt =
            "$configuredLocale|$incognito|" +
                "${currentAppPackage().orEmpty()}|$phraseSuggestionsOn|$blockOffensiveOn|$learningGeneration"
        com.shade.keyboard.engine.SuggestionCache.get(prev2, prev1, prefix)?.let { cached ->
            ensureFinalShownFeatures(cached, prefix, prev1)
            setCandidates(cached)
            return
        }
        suggestDebounceJob = scope.launch {
            delay(ShadeService.SUGGEST_DEBOUNCE_MS)
            if (!isActive) return@launch
            suggestJob = scope.launch(Dispatchers.Default) {
                // S4 — capture the salt: a cancelled sibling pipeline can overwrite the
                // global between our get and put, filing this result under the wrong
                // app/locale/incognito context. Re-check before writing.
                val cacheSalt = "$configuredLocale|$incognito|" +
                    "${currentAppPackage().orEmpty()}|$phraseSuggestionsOn|$blockOffensiveOn|$learningGeneration"
                com.shade.keyboard.engine.SuggestionCache.salt = cacheSalt
                com.shade.keyboard.engine.SuggestionCache.get(prev2, prev1, prefix)?.let { cached ->
                    ensureFinalShownFeatures(cached, prefix, prev1)
                    withContext(Dispatchers.Main.immediate) { setCandidates(cached) }
                    return@launch
                }
                // isRealWord: a listed misspelling ("teh", "definately") still gets spelling rescue.
                val known = dict.isRealWord(prefix)
                val stage1 = LinkedHashSet<String>()
                val effectivePrefix = prefix
                val rawPredictions = withContext(Dispatchers.Default) {
                    neural?.predictNext(neuralCtx, effectivePrefix, 24).orEmpty()
                }
                val neuralPrefixCandidates = if (effectivePrefix.isNotEmpty() && personalLearningAllowed()) {
                    val userWords = userWordMemory.scoresWithPrefix(effectivePrefix, 24)
                    com.shade.keyboard.engine.UserVocabularyInjector.inject(
                        rawPredictions, userWords, effectivePrefix, 24
                    ).map { it.first }
                } else {
                    rawPredictions.map { it.first }
                }
                stage1.addAll(neuralPrefixCandidates)
                val grammarCandidates = GrammarEngine.suggest(contextWords, prefix, 6)
                val grammarTop = grammarCandidates.firstOrNull()
                val smartCandidates = HeuristicSuggestionEngine.smart(contextWords, effectivePrefix, 16)
                val trigramCandidates = HeuristicSuggestionEngine.trigram(contextWords, effectivePrefix, 12)
                val phraseCandidates = HeuristicSuggestionEngine.phrase(prev1, effectivePrefix, 12)
                val contextCandidates = prev1
                    ?.let { dict.predictNext(prev2, it, 48) }
                    .orEmpty()
                    .filter { it.startsWith(effectivePrefix, ignoreCase = true) }
                stage1.addAll(grammarCandidates)
                stage1.addAll(smartCandidates)
                stage1.addAll(trigramCandidates)
                stage1.addAll(phraseCandidates)
                stage1.addAll(contextCandidates)
                stage1.addAll(dict.suggestAsync(prefix, 48))
                val seenLower = HashSet<String>()
                val strictStage1 = stage1.filter {
                    it.startsWith(prefix, ignoreCase = true) && seenLower.add(it.lowercase())
                }
                stage1.clear()
                stage1.addAll(strictStage1)
                val stage2 = if (prev1 != null) {
                    dict.rerankWithContext(prev2, prev1, stage1.toList())
                } else stage1.toList()
                val stage3 = if (stage2.size >= 2 && layout != null && touches.isNotEmpty()) {
                    val a = stage2[0]
                    val b = stage2[1]
                    // Wider spatial gate: the old same-length+same-first-two-letters
                    // case almost never fired. Near-ties within edit distance 1 are
                    // equally ambiguous — let the touch trace decide those too.
                    if ((a.length == b.length && a.take(2) == b.take(2)) ||
                        (prefix.length >= 3 && levDistance(a, b) <= 1)
                    ) {
                        SpatialScorer.tiebreak(stage2, touches, layout)
                    } else stage2
                } else stage2
                var ranked = withContext(Dispatchers.Default) {
                    val bigramScores = dict.bigramModel
                        ?.predict(prev2, prev1, stage3.size * 2)
                        ?.associate { it.first.lowercase() to it.second }
                        .orEmpty()
                    (neural as? NeuralPredictionEngine)
                        ?.rerankPrefix(neuralCtx, effectivePrefix, stage3, bigramScores)
                        ?: neural?.rerankPrefix(neuralCtx, effectivePrefix, stage3)
                } ?: stage3
                ranked = safeSuggestion(ranked) {
                    withContext(Dispatchers.Default) {
                        learnedRankCandidates(
                            candidates = ranked,
                            typedPrefix = prefix,
                            contextWords = contextWords
                        )
                    }
                }
                // Edit-distance-1 candidates (SymSpell-style) for unknown prefixes:
                // the strictStage1 startsWith filter can never surface a mid-word
                // typo fix ("helo"→"hello", "teh"→"the"), so the pool gets them
                // explicitly and the learned rerank decides whether they fit.
                if (!known && prefix.length in 2..24) {
                    val edits1 = dict.symSpellCandidates(prefix)
                        .filter { it.length in 1..24 && levDistance(prefix, it) <= 2 }
                        .take(8)
                    if (edits1.isNotEmpty()) ranked = (ranked + edits1).distinct()
                }
                // (weight, source, candidates) — the source label drives the
                // per-source acceptance learning in SuggestionSourceWeights.
                val injections = ArrayList<Triple<Float, String, List<String>>>(8)
                if (phraseSuggestionsOn) {
                    val phraseCompletions = com.shade.keyboard.engine.PhraseCompletion
                        .suggestPhraseCompletions(contextWords, prefix, limit = 3)
                    if (phraseCompletions.isNotEmpty()) injections.add(Triple(0.90f, "phrase", phraseCompletions))
                } else {
                    val phraseCompletions = com.shade.keyboard.engine.PhraseCompletion
                        .suggestPhraseCompletions(contextWords, prefix, limit = 3)
                        .filter { !it.contains(' ') }
                    if (phraseCompletions.isNotEmpty()) injections.add(Triple(0.90f, "phrase", phraseCompletions))
                }
                if (phraseSuggestionsOn && FieldTypeDetector.shouldSmartCompose(currentFieldType)) {
                    val smartResponses = com.shade.keyboard.engine.SmartResponseComposer.suggest(prefix, limit = 2)
                    if (smartResponses.isNotEmpty()) injections.add(Triple(0.85f, "smart", smartResponses))
                }
                val extendedContext = com.shade.keyboard.engine.CrossSentenceContext.extendContext(contextWords)
                val rawBeforeForSentence = currentInputConnection?.getTextBeforeCursor(40, 0)?.toString().orEmpty()
                    .let { if (prefix.isNotEmpty() && it.endsWith(prefix, ignoreCase = true)) it.dropLast(prefix.length) else it }
                if (com.shade.keyboard.engine.CrossSentenceContext.isSentenceStart(extendedContext) ||
                    com.shade.keyboard.engine.CrossSentenceContext.endsWithSentenceTerminator(rawBeforeForSentence)) {
                    val starters = com.shade.keyboard.engine.CrossSentenceContext.sentenceStarters(prefix, limit = 2)
                    val filteredStarters = if (phraseSuggestionsOn) starters
                    else starters.filter { !it.contains(' ') }
                    if (filteredStarters.isNotEmpty()) injections.add(Triple(0.70f, "starters", filteredStarters))
                }
                val timeWords = com.shade.keyboard.engine.GreetingTimeBias.timeAwareWords(prefix)
                if (timeWords.isNotEmpty()) injections.add(Triple(0.60f, "time", timeWords))
                val numberSuggestions = SuggestionHeuristics.numbersForContext(extendedContext, prefix)
                if (numberSuggestions.isNotEmpty()) injections.add(Triple(0.75f, "numbers", numberSuggestions))
                val emojiSuggestions = com.shade.keyboard.engine.EmojiContextPredictor.suggest(prev1, limit = 2)
                if (emojiSuggestions.isNotEmpty()) injections.add(Triple(0.50f, "emoji", emojiSuggestions))
                if (prefix.isEmpty()) {
                    val nwpWords = nextWordScorer
                        ?.takeIf { it.isAvailable }
                        ?.suggest(contextWords, limit = 2)
                        .orEmpty()
                    if (nwpWords.isNotEmpty()) injections.add(Triple(0.70f, "nwp", nwpWords))
                }
                ranked = rejectionTracker.filter(ranked)
                var prependedFix: String? = null
                val appWords = perAppVocabSnapshot.wordsForPrefix(prefix, limit = 2)
                if (appWords.isNotEmpty()) injections.add(Triple(0.80f, "appvocab", appWords))
                com.shade.keyboard.engine.ConfusablePairs.correct(prefix, prev1)?.let { conf ->
                    if (ranked.none { it.equals(conf, ignoreCase = true) }) {
                        ranked = (listOf(conf) + ranked).distinct()
                        prependedFix = conf
                    }
                }
                if (ranked.size < 3) {
                    val phonetic = com.shade.keyboard.engine.PhoneticMatcher
                        .findPhoneticMatches(prefix, dict.suggest(prefix, 32), limit = 2)
                    if (phonetic.isNotEmpty()) {
                        ranked = (ranked + phonetic).distinct()
                    }
                }
                com.shade.keyboard.engine.PunctuationPredictor
                    .suggestPunctuation(contextWords)?.let { punct ->
                        if (ranked.none { it == punct }) {
                            ranked = (ranked + listOf(punct)).distinct().take(6)
                        }
                    }
                run {
                    val sentenceCompletions = com.shade.keyboard.engine.SentenceCompleter
                        .suggest(contextWords, limit = 2)
                    val kept = if (phraseSuggestionsOn) sentenceCompletions
                    else sentenceCompletions.filter { !it.contains(' ') }
                    if (kept.isNotEmpty()) injections.add(Triple(0.85f, "sentence", kept))
                }
                if (!known && prefix.length >= 2) {
                    barSpellFix(prefix, prev1)?.let { fix ->
                        if (ranked.none { it.equals(fix, ignoreCase = true) }) {
                            ranked = (listOf(fix) + ranked).distinct()
                            prependedFix = fix
                        }
                    }
                }
                // Per-source weight learning: each injection's hand-set prior is
                // scaled by its learned acceptance multiplier before the merge —
                // the priors act as seeds that acceptance data tunes online.
                val tunedInjections = injections.map { (weight, source, words) ->
                    Triple(weight * suggestionSourceWeights.multiplier(source), source, words)
                }
                val mergedScores = com.shade.keyboard.engine.SuggestionFinalizer
                    .mergeScoredWithScores(
                        ranked,
                        tunedInjections.map { (w, _, words) -> w to words },
                        rankedScores = lastLearnedScores
                    )
                // Attribution for the shown list: injection sources win over "ml"
                // (a specific source beats the general ranked list).
                val sources = HashMap<String, String>()
                for ((_, source, words) in tunedInjections) {
                    for (w in words) sources.putIfAbsent(w.lowercase(), source)
                }
                for (w in ranked) sources.putIfAbsent(w.lowercase(), "ml")
                lastShownSources = sources
                ranked = mergedScores.keys.toList()
                ranked = rejectionTracker.filter(ranked)
                ranked = com.shade.keyboard.engine.MorphologicalDiversity.deduplicate(ranked, limit = 6)
                // S3 — exploration exists to learn which candidate wins; in incognito or
                // learning-off sessions nothing is learned, so shuffling the bar only
                // degrades suggestions for no data.
                if (personalLearningAllowed() && rankerLearningAllowed() &&
                    onlineRankerTrainer.shouldExplore() && ranked.size > 2
                ) {
                    val s0 = mergedScores[ranked[0]]
                    val s1 = mergedScores[ranked[1]]
                    val knownTopVsUnknownRunner = dict.contains(ranked[0].lowercase()) &&
                        !dict.contains(ranked[1].lowercase())
                    if (s0 != null && s1 != null && ranked[0] != prependedFix &&
                        !knownTopVsUnknownRunner &&
                        kotlin.math.abs(s0 - s1) < 0.15f
                    ) {
                        val mutable = ranked.toMutableList()
                        val tmp = mutable[0]
                        mutable[0] = mutable[1]
                        mutable[1] = tmp
                        ranked = mutable
                    }
                }
                val shown = com.shade.keyboard.engine.SuggestionFinalizer.finalize(
                    prefix = prefix,
                    known = known,
                    grammarTop = if (blockOffensiveOn) grammarTop?.takeUnless {
                        com.shade.keyboard.engine.ProfanityFilter.isOffensive(it)
                    } else grammarTop,
                    ranked = filterOffensive(ranked),
                    phraseSuggestionsOn = phraseSuggestionsOn
                )
                ensureFinalShownFeatures(shown, prefix, prev1)
                if (com.shade.keyboard.engine.SuggestionCache.salt == cacheSalt) {
                    com.shade.keyboard.engine.SuggestionCache.put(prev2, prev1, prefix, shown)
                }
                withContext(Dispatchers.Main.immediate) { setCandidates(shown) }
            }
        }
    }}

    internal fun centerBest(l: List<String>): List<String> = with(svc) {
        com.shade.keyboard.engine.SuggestionFinalizer.centerBest(l)
    }

    internal fun filterOffensive(candidates: List<String>): List<String> = with(svc) {
        if (blockOffensiveOn) candidates.filterNot {
            com.shade.keyboard.engine.ProfanityFilter.isOffensive(it)
        } else candidates
    }

    internal fun currentSuggestionStyle(): SuggestionCasing.Style { with(svc) {
        val typed = when {
            composing.isNotEmpty() -> composing.toString()
            !canCompose -> currentTypedWordFromField()
            else -> ""
        }
        return SuggestionCasing.styleFor(mode == ShadeService.Mode.LETTERS, shiftState, typed)
    }}

    internal fun casedCandidates(raw: List<String>): List<String> { with(svc) {
        if (raw.isEmpty()) return raw
        val style = currentSuggestionStyle()
        return raw.map { SuggestionCasing.apply(it, style, lastClipText) }
    }}

    internal fun refreshCandidateCase() { with(svc) {
        if (!svc.slotsReady() || candidates.isEmpty()) return
        val display = casedCandidates(candidates)
        if (display == shownWords) return
        shownWords = display
        for (i in 0 until 3) {
            val w = display.getOrNull(i) ?: ""
            if (slots[i].text.toString() != w) slots[i].text = w
        }
    }}

    internal fun resetCandidates() { with(svc) {
        candidates = emptyList()
        shownWords = emptyList()
        lastShownCandidates = emptyList()
        if (!svc.slotsReady()) return
        slotAnimator?.cancel()
        for (i in 0 until 3) {
            slots[i].text = ""
            slotOlds[i].text = ""
            slotOlds[i].alpha = 0f
            slotOlds[i].visibility = View.GONE
        }
    }}

    internal fun setCandidates(list: List<String>) { with(svc) {
        if (list.isNotEmpty()) {
            lastClipText = null
        }
        val effective: List<String> =
            if (list.isEmpty() && lastClipText != null && !incognito &&
                !fieldNoPersonalizedLearning && !fieldSecureInput
            ) {
                listOf(lastClipText!!)
            } else {
                list
            }
        val display = casedCandidates(effective)
        val rawChanged = effective != candidates
        if (!rawChanged && display == shownWords) return
        if (rawChanged) {
            if (insightsAllowed() && effective.isNotEmpty()) typingStatsStore.recordSuggestionShown()
            // Episode impression state: remember the FINAL list shown for the word
            // being typed. The shown/accepted counters are recorded ONCE per
            // committed word (flushSuggestionEpisode from pickSuggestion / endWord)
            // — counting here inflated "shown" ~20x per accepted word and put
            // several SharedPreferences writes per keystroke on this path.
            if (effective.isNotEmpty()) {
                episodeShownList = effective
                episodeHasBar = true
            } else {
                episodeShownList = emptyList()
                episodeHasBar = false
            }
        }
        val old = shownWords
        candidates = effective
        shownWords = display
        lastShownCandidates = if (list.isNotEmpty()) effective else emptyList()
        if (rawChanged) candidatesShownAt = SystemClock.elapsedRealtime()
        slotAnimator?.cancel()
        var anyChanged = false
        for (i in 0 until 3) {
            val newWord = display.getOrNull(i) ?: ""
            val oldWord = old.getOrNull(i) ?: ""
            if (newWord == oldWord) continue
            anyChanged = true
            slotOlds[i].text = oldWord
            slotOlds[i].alpha = 1f
            slotOlds[i].visibility = if (oldWord.isEmpty()) View.GONE else View.VISIBLE
            slots[i].text = newWord
            slots[i].alpha = 0f
            slots[i].scaleX = if (i == 1) 0.95f else 1f
            slots[i].scaleY = if (i == 1) 0.95f else 1f
            slots[i].setTypeface(null, if (i == 1) Typeface.BOLD else Typeface.NORMAL)
        }
        if (!anyChanged) return
        slotAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ShadeMotion.CANDIDATE_SWAP_MS
            interpolator = ShadeMotion.FAST_OUT_SLOW_IN
            addUpdateListener {
                val t = it.animatedValue as Float
                for (i in 0 until 3) {
                    slotOlds[i].alpha = 1f - t
                    slots[i].alpha = t
                    if (i == 1) {
                        val s = 0.95f + 0.05f * t
                        slots[i].scaleX = s
                        slots[i].scaleY = s
                    }
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    for (i in 0 until 3) {
                        slotOlds[i].alpha = 0f
                        slotOlds[i].visibility = View.GONE
                        slots[i].alpha = 1f
                        slots[i].scaleX = 1f
                        slots[i].scaleY = 1f
                    }
                }
            })
            start()
        }
    }}

    /**
     * One impression per word-typing episode: the FINAL candidate list just
     * before the word was committed. Called from the two commit paths —
     * [pickSuggestion] (tap) and endWord (typed word, including autocorrect).
     * A tap counts as an explicit acceptance; a typed word that was in the
     * shown list counts as an implicit one (the user chose to keep their own
     * spelling from the bar). An abandoned word (deleted, no commit) counts
     * nothing — conservative, but the old per-keystroke counting was far more
     * biased in the opposite direction.
     */
    internal fun flushSuggestionEpisode(acceptedWord: String?, viaTap: Boolean) { with(svc) {
        val shownFinal = episodeShownList
        episodeShownList = emptyList()
        val hadBar = episodeHasBar
        episodeHasBar = false
        if (!hadBar || shownFinal.isEmpty() || !personalLearningAllowed()) return
        acceptanceRateAdapter.recordShown()
        if (acceptedWord != null) acceptanceRateAdapter.recordAccepted()
        if (calibratorLearningAllowed()) {
            shownFinal.take(3).filter { it.isNotEmpty() }.forEach { w ->
                lastRawRankerScores[w]?.let { raw -> confidenceCalibrator.recordShown(raw) }
            }
            acceptedWord?.let {
                lastRawRankerScores[it]?.let { raw -> confidenceCalibrator.recordAcceptance(raw) }
            }
        }
        // Per-source attribution: one impression per shown candidate, one
        // acceptance for the committed word. viaTap currently weights taps and
        // typed-in-list acceptances equally for MEASUREMENT; the TRAINING rate
        // differs (pickSuggestion trains taps at half rate, endWord at full).
        for (w in shownFinal.take(3).filter { it.isNotEmpty() }) {
            suggestionSourceWeights.recordShown(lastShownSources[w.lowercase()] ?: "ml")
        }
        acceptedWord?.let {
            suggestionSourceWeights.recordAccepted(lastShownSources[it.lowercase()] ?: "ml")
        }
        sentencePositionScorer.recordShown(
            sentencePositionScorer.currentPosition(contextWordsExcluding(acceptedWord.orEmpty(), sentenceBounded = true))
        )
    }}

    internal fun pickSuggestion(i: Int) { with(svc) {
        val w = candidates.getOrNull(i) ?: return
        if (w.isEmpty()) return
        // No connection = nothing will be inserted: bail BEFORE counting the tap as an
        // acceptance and training every learner on text that never reached the field.
        val ic = currentInputConnection ?: return
        val shown = shownWords.getOrNull(i)?.takeIf { it.isNotEmpty() } ?: w
        val wasClipboardChip = lastClipText != null && w == lastClipText
        if (wasClipboardChip) lastClipText = null
        if (insightsAllowed()) typingStatsStore.recordSuggestionAccepted()
        val typed = composing.toString().ifEmpty { currentTypedWordFromField() }
        val prevWords = contextWordsExcluding(typed, sentenceBounded = true)
        val prev1 = prevWords.lastOrNull()
        val prev2 = prevWords.dropLast(1).lastOrNull()
        val learnable = isLearnableWord(w) && !wasClipboardChip
        // One impression for this episode + an explicit tap acceptance.
        flushSuggestionEpisode(w.takeIf { learnable }, viaTap = true)
        if (personalLearningAllowed() && learnable) {
            onlineRankerTrainer.setLearningRateMultiplier(acceptanceRateAdapter.learningRateMultiplier())
        }
        if (learnable) sessionBigramBoost.observeBigram(prev1, w)
        val pos = sentencePositionScorer.currentPosition(prevWords)
        if (personalLearningAllowed() && learnable) {
            sentencePositionScorer.recordAcceptance(pos)
        }
        if (learnable && learnOn && personalLearningAllowed()) {
            if (userWordMemory.score(w) <= 0f) learningGeneration++
            // Half-weight bump: a tapped suggestion used to raise its own
            // ranking features at full strength (self-reinforcement). A fully
            // typed word is the stronger personalization signal — see endWord.
            userWordMemory.bump(w, 0.5f)
        }
        if (learnable && adaptiveLearningAllowed()) {
            adaptiveWordMemory.record(w)
        }
        if (learnable && appContextLearningAllowed()) {
            appContextModel.recordWord(w)
        }
        if (learnable && (rankerLearningAllowed() || calibratorLearningAllowed())) {
            lastRankedFeatures[w]?.let { positive ->
                if (rankerLearningAllowed()) {
                    val negatives = lastShownCandidates
                        .filterNot { it.equals(w, ignoreCase = true) }
                        .mapNotNull { lastRankedFeatures[it] }
                    // Taps train at HALF the default rate: a tap is a weaker
                    // signal than a fully typed word (endWord trains those at
                    // full rate), and full-strength tap training fed the
                    // self-reinforcement loop.
                    onlineRankerTrainer.adapt(positive, negatives, learningRate = 0.015f)
                }
                if (calibratorLearningAllowed()) {
                    lastRawRankerScores[w]?.let { raw -> confidenceCalibrator.recordAcceptance(raw) }
                }
            }
        }
        clearUndo()
        clearCorrectionEvent()
        val spaceAppended = shown.isNotEmpty() && shown[0].isLetter()
        val undoChars = shown.length + if (spaceAppended) 1 else 0
        if (undoChars > 0) {
            val cursorNow = currentCursorPos()
            val expectedCursor = if (cursorNow >= 0) cursorNow - typed.length + undoChars else -1
            pushUndo(undoChars, typed, expectedCursor)
        }
        ic.beginBatchEdit()
        try {
            if (composing.isNotEmpty()) {
                composing.clear()
                ic.commitText(shown, 1)
            } else {
                if (typed.isNotEmpty()) ic.deleteSurroundingText(typed.length, 0)
                ic.commitText(shown, 1)
            }
            if (typed.isNotEmpty() && tailValid && tail.endsWith(typed, ignoreCase = true)) {
                popTail(typed.length)
            }
            appendTail(shown)
            if (shown.isNotEmpty() && shown[0].isLetter()) {
                ic.commitText(" ", 1)
                appendTail(" ")
            }
        } finally {
            ic.endBatchEdit()
        }
        if (learnable && learnOn && personalLearningAllowed() && canCompose) {
            dict.learn(w, prev2 = prev2, prev1 = prev1)
        }
        lastSpaceTime = 0L
        afterText()
    }}
}
