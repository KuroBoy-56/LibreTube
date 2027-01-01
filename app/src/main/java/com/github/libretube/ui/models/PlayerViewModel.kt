package com.github.libretube.ui.models

import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.media3.common.util.UnstableApi
import com.github.libretube.api.obj.Segment
import com.github.libretube.helpers.PlayerHelper

@UnstableApi
class PlayerViewModel : ViewModel() {

    // No choice uses the default. A choice with a null key means explicitly off.
    data class CaptionChoice(val videoId: String, val key: String?)

    var segments = MutableLiveData<List<Segment>>()
    var captionChoice: CaptionChoice? = null
    var sponsorBlockConfig = PlayerHelper.getSponsorBlockCategories()

    var isOrientationChangeInProgress = false
}