package com.localagent.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.ScrollView
import android.widget.TextView
import android.widget.VideoView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

/** Lightweight on-device project and video preview UI; VideoView streams through Android's media decoder. */
class VideoStudioActivity : Activity() {
    private lateinit var container: LinearLayout
    private lateinit var player: VideoView
    private lateinit var status: TextView
    private var controller: MediaController? = null
    private val activityScope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var renderJob:Job?=null
    internal lateinit var renderDemoButton:Button
    internal var onRenderFinished:((com.localagent.video.AndroidVideoEncoder.Result?,Throwable?)->Unit)?=null
    internal var onVideoPrepared:(()->Unit)?=null
    internal var onVideoCompleted:(()->Unit)?=null
    internal var onPlaybackError:((Int,Int)->Unit)?=null
    internal fun previewExportedVideo(uri:Uri) { play(uri,null) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Friday Video Studio"
        container = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(28,24,28,24) }
        container.addView(TextView(this).apply { text="Video Studio · experimental"; textSize=22f })
        status = TextView(this).apply { text="Choose a saved project or rendered video."; setPadding(0,12,0,12) }
        container.addView(status)
        player = VideoView(this).apply { visibility=View.GONE }
        controller=MediaController(this)
        player.setMediaController(controller); controller?.setAnchorView(player)
        container.addView(player,LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,520))
        container.addView(Button(this).apply { text="Refresh projects and videos"; setOnClickListener { refresh() } })
        container.addView(Button(this).apply {
            text="Cancel active render"
            setOnClickListener { status.text=if(com.localagent.video.AndroidVideoEncoder.cancelActive()) "Cancellation requested; partial output will be discarded." else "No active render is running." }
        })
        renderDemoButton=Button(this).apply { text="Render local demo video"; setOnClickListener { renderDemo() } }
        container.addView(renderDemoButton)
        setContentView(ScrollView(this).apply { addView(container) })
        refresh()
    }

    private fun refresh() {
        while(container.childCount>6) container.removeViewAt(6)
        val root=File(filesDir,"VideoProjects")
        root.listFiles()?.filter { it.isDirectory && File(it,"project.json").isFile }?.sortedByDescending { it.lastModified() }?.forEach { folder ->
            val meta=runCatching { JSONObject(File(folder,"project.json").readText()) }.getOrNull() ?: return@forEach
            val title=meta.optString("title",folder.name)
            container.addView(Button(this).apply {
                text="Project: $title · ${meta.optInt("durationSeconds")} sec · ${meta.optString("status")}"; isAllCaps=false
                setOnClickListener { status.text="Editable project: ${folder.name}. Creative plan saved; no render is implied." }
            })
        }
        enumerateVideos().forEach { video ->
            container.addView(Button(this).apply {
                text="Play: ${video.label}"; isAllCaps=false
                setOnClickListener { play(video.uri,video.file) }
            })
        }
        if(container.childCount==6) status.text="No saved Video Studio projects or rendered videos yet. Enable the experimental Video Studio toggle and say ‘render local demo video’."
    }

    private fun renderDemo() {
        if(renderJob?.isActive==true) return
        renderDemoButton.isEnabled=false
        status.text="Rendering the original fox-and-rabbit scene…"
        renderJob=activityScope.launch {
            try {
                val encoder=com.localagent.video.AndroidVideoEncoder(this@VideoStudioActivity)
                val rendered=encoder.renderFoxRabbitDemo { p -> runOnUiThread { status.text="Rendering ${p.percent}% · frame ${p.frame}/${p.totalFrames}" } }
                status.text="Export complete · ${rendered.width}×${rendered.height} · ${rendered.samples} frames · ${rendered.uri}"
                refresh()
                onRenderFinished?.invoke(rendered,null)
            } catch(t:Throwable) {
                status.text=if(t is kotlinx.coroutines.CancellationException) "Render cancelled; incomplete output discarded." else "Render failed: ${t.message ?: t.javaClass.simpleName}"
                onRenderFinished?.invoke(null,t)
            } finally { renderDemoButton.isEnabled=true }
        }
    }

    private data class LocalVideo(val label:String,val uri:Uri?=null,val file:File?=null)
    private fun enumerateVideos():List<LocalVideo> {
        val result=mutableListOf<LocalVideo>()
        if(Build.VERSION.SDK_INT>=29) {
            val projection=arrayOf(MediaStore.Video.Media._ID,MediaStore.Video.Media.DISPLAY_NAME,MediaStore.Video.Media.DATE_ADDED)
            contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,projection,null,null,"${MediaStore.Video.Media.DATE_ADDED} DESC")?.use { cursor ->
                val id=cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID);val name=cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                while(cursor.moveToNext()) {
                    val item=Uri.withAppendedPath(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,cursor.getLong(id).toString())
                    result+=LocalVideo(cursor.getString(name),uri=item)
                }
            }
        } else {
            val folder=File(getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES),"Friday")
            folder.listFiles { f -> f.extension.equals("mp4",true) }?.sortedByDescending { it.lastModified() }?.forEach { result+=LocalVideo(it.name,file=it) }
        }
        return result
    }

    private fun play(uri:Uri?,file:File?) {
        try {
            player.visibility=View.VISIBLE
            if(uri!=null) player.setVideoURI(uri) else player.setVideoPath(requireNotNull(file).absolutePath)
            player.setOnPreparedListener { media ->
                status.text="Preview · ${media.videoWidth}×${media.videoHeight} · ${media.duration/1000}s"
                player.start()
                onVideoPrepared?.invoke()
            }
            player.setOnCompletionListener { status.text="Playback complete."; onVideoCompleted?.invoke() }
            player.setOnErrorListener { _,what,extra -> status.text="Could not play this video (decoder error $what/$extra)."; onPlaybackError?.invoke(what,extra); true }
        } catch(t:Throwable) { status.text="Playback unavailable: ${t.message?.take(120) ?: "unknown error"}" }
    }

    override fun onStop() { if(::player.isInitialized) player.stopPlayback(); super.onStop() }
    override fun onDestroy() { controller?.hide(); controller=null; activityScope.cancel(); super.onDestroy() }
}
