package app.trame.player

import android.content.Context
import android.view.MotionEvent
import android.widget.MediaController

// MediaController calls seekTo for every movement of the thumb. Show its
// preview time while dragging, then seek the stream once when the finger lifts.
internal class SeekController(context: Context) : MediaController(context) {
    private var player: MediaPlayerControl? = null
    private var touching = false
    private var preview: Int? = null

    override fun setMediaPlayer(next: MediaPlayerControl) {
        player = next
        touching = false
        preview = null
        super.setMediaPlayer(object : MediaPlayerControl by next {
            override fun seekTo(pos: Int) {
                if (touching) preview = pos else next.seekTo(pos)
            }
            override fun getCurrentPosition(): Int = preview ?: next.currentPosition
        })
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            touching = true
            preview = null
        }
        val handled = super.dispatchTouchEvent(event)
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            touching = false
            val position = preview
            preview = null
            if (position != null && action == MotionEvent.ACTION_UP) player?.seekTo(position)
        }
        return handled
    }
}
