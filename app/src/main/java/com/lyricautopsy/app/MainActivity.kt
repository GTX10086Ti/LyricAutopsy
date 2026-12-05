package com.lyricautopsy.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import com.lyricautopsy.app.audioimport.AudioImportDraftFactory
import com.lyricautopsy.app.baseline.BaselineContentProvider
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject
    lateinit var baselineContentProvider: BaselineContentProvider

    @Inject
    lateinit var audioImportDraftFactory: AudioImportDraftFactory

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                LyricAutopsyApp(baselineContentProvider, audioImportDraftFactory)
            }
        }
    }
}
