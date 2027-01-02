package com.momoandmimi.share

import android.app.Activity
import android.content.Context
import androidx.compose.runtime.mutableStateOf
import com.unity3d.mediation.LevelPlay
import com.unity3d.mediation.LevelPlayAdError
import com.unity3d.mediation.LevelPlayAdInfo
import com.unity3d.mediation.LevelPlayAdSize
import com.unity3d.mediation.LevelPlayBannerAdView
import com.unity3d.mediation.LevelPlayBannerAdViewListener
import com.unity3d.mediation.LevelPlayConfiguration
import com.unity3d.mediation.LevelPlayInitError
import com.unity3d.mediation.LevelPlayInitListener
import com.unity3d.mediation.LevelPlayInitRequest
import com.unity3d.mediation.LevelPlayInterstitialAd
import com.unity3d.mediation.LevelPlayInterstitialAdListener

/**
 * Owns the LevelPlay lifecycle for the host Activity.
 * Ads stay disabled until dashboard identifiers are supplied at build time.
 */
class LevelPlayAdsController(private val activity: Activity) {
    val initialized = mutableStateOf(false)
    private var interstitialAd: LevelPlayInterstitialAd? = null

    fun initialize() {
        val appKey = BuildConfig.UNITY_LEVELPLAY_APP_KEY.trim()
        if (appKey.isEmpty()) return

        val request = LevelPlayInitRequest.Builder(appKey).build()
        LevelPlay.init(activity, request, object : LevelPlayInitListener {
            override fun onInitFailed(error: LevelPlayInitError) {
                initialized.value = false
            }

            override fun onInitSuccess(configuration: LevelPlayConfiguration) {
                initialized.value = true
                createInterstitialIfConfigured()
            }
        })
    }

    private fun createInterstitialIfConfigured() {
        val adUnitId = BuildConfig.UNITY_LEVELPLAY_INTERSTITIAL_AD_UNIT_ID.trim()
        if (adUnitId.isEmpty()) return

        interstitialAd = LevelPlayInterstitialAd(adUnitId).also { ad ->
            ad.setListener(object : LevelPlayInterstitialAdListener {
                override fun onAdLoaded(adInfo: LevelPlayAdInfo) = Unit
                override fun onAdLoadFailed(error: LevelPlayAdError) = Unit
                override fun onAdDisplayed(adInfo: LevelPlayAdInfo) = Unit
                override fun onAdDisplayFailed(error: LevelPlayAdError, adInfo: LevelPlayAdInfo) {
                    ad.loadAd()
                }
                override fun onAdClicked(adInfo: LevelPlayAdInfo) = Unit
                override fun onAdClosed(adInfo: LevelPlayAdInfo) {
                    ad.loadAd()
                }
                override fun onAdInfoChanged(adInfo: LevelPlayAdInfo) = Unit
            })
            ad.loadAd()
        }
    }

    fun showInterstitial() {
        if (activity.isFinishing || activity.isDestroyed) return
        interstitialAd?.let { ad ->
            if (ad.isAdReady()) ad.showAd(activity)
        }
    }

    fun createBanner(context: Context): LevelPlayBannerAdView? {
        if (!initialized.value) return null
        val adUnitId = BuildConfig.UNITY_LEVELPLAY_BANNER_AD_UNIT_ID.trim()
        if (adUnitId.isEmpty()) return null

        val config = LevelPlayBannerAdView.Config.Builder()
            .setAdSize(LevelPlayAdSize.BANNER)
            .build()
        return LevelPlayBannerAdView(context, adUnitId, config).also { banner ->
            banner.setBannerListener(object : LevelPlayBannerAdViewListener {
                override fun onAdLoaded(adInfo: LevelPlayAdInfo) = Unit
                override fun onAdLoadFailed(error: LevelPlayAdError) = Unit
                override fun onAdDisplayed(adInfo: LevelPlayAdInfo) = Unit
                override fun onAdDisplayFailed(adInfo: LevelPlayAdInfo, error: LevelPlayAdError) = Unit
                override fun onAdClicked(adInfo: LevelPlayAdInfo) = Unit
                override fun onAdExpanded(adInfo: LevelPlayAdInfo) = Unit
                override fun onAdCollapsed(adInfo: LevelPlayAdInfo) = Unit
                override fun onAdLeftApplication(adInfo: LevelPlayAdInfo) = Unit
            })
            banner.loadAd()
        }
    }
}
