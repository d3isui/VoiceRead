package com.voiceread.app

import kotlinx.coroutines.flow.first
import android.app.Application
import com.voiceread.app.data.AppDatabase
import com.voiceread.app.data.VoiceReadRepository
import com.voiceread.app.service.ChapterAudioCacheManager
import com.voiceread.app.service.ModelDownloadManager
import com.voiceread.app.service.TtsPlaybackController

class VoiceReadApp : Application() {
    lateinit var database: AppDatabase
        private set
    lateinit var repository: VoiceReadRepository
        private set
    lateinit var modelManager: ModelDownloadManager
        private set
    lateinit var audioCache: ChapterAudioCacheManager
        private set
    lateinit var playbackController: TtsPlaybackController
    /** English fork: books handed to the PC to make by itself, and collected later. */
    lateinit var pcHandoff: com.voiceread.app.service.PcBookHandoff
        private set
    lateinit var directorRunner: com.voiceread.app.service.DirectorRunner
        private set

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.get(this)
        repository = VoiceReadRepository(this, database)
        modelManager = ModelDownloadManager(this)
        directorRunner = com.voiceread.app.service.DirectorRunner(this, repository)
        audioCache = ChapterAudioCacheManager(this)
        // English fork: cached speech is stored compressed when the setting is on and the codec works here
        audioCache.codec = com.voiceread.app.service.OpusLineAudioCodec
        val perfSettings = com.voiceread.app.service.PerfSettings.of(this)
        audioCache.compressNewAudio = { perfSettings.state.value.compressAudio }
        playbackController = TtsPlaybackController(
            context = this,
            modelManager = modelManager,
            audioCache = audioCache,
            onLatentsExtracted = { vid, spk, codes -> repository.updateVoiceLatents(vid, spk, codes) },
            onProgressUpdated = { bid, ch, line -> repository.updateProgress(bid, ch, line) },
            // English fork: the player fetches the next chapter itself, whichever screen is open
            loadChapter = { bid, idx ->
                val book = repository.observeBook(bid).first()
                val chapters = repository.getChapters(bid)
                if (book == null || idx !in chapters.indices) null else {
                    com.voiceread.app.service.TtsPlaybackController.ChapterToPlay(
                        bookTitle = book.title,
                        chapterTitle = chapters[idx].title,
                        lines = repository.loadChapterScript(book, idx),
                        characters = repository.observeCharacters(bid).first(),
                        voices = repository.voicesFlow.first()
                    )
                }
            }
        )
        pcHandoff = com.voiceread.app.service.PcBookHandoff(this, playbackController, audioCache)
        com.voiceread.app.service.SpeechRate.init(this)
    }
}
