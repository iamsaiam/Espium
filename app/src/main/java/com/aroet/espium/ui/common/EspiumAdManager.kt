package com.aroet.espium.ui.common

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.aroet.espium.R
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback

internal object EspiumAdManager {
    // --- Session Counters & Capping ---
    private var downloadClickCount = 0
    private var sessionRewardedAdsShown = 0
    private const val MAX_REWARDED_ADS_PER_SESSION = 4

    private var sessionInterstitialsShown = 0
    private var lastInterstitialTimeMs = 0L
    private var transitionActionCount = 0
    private const val MAX_INTERSTITIALS_PER_SESSION = 2
    private const val MIN_INTERSTITIAL_GAP_MS = 180_000L // 3 minutes

    // --- Cached Ads ---
    private var cachedRewardedAd: java.lang.ref.WeakReference<RewardedAd>? = null
    private var isPreloadingRewarded = false

    private var cachedInterstitialAd: java.lang.ref.WeakReference<InterstitialAd>? = null
    private var isPreloadingInterstitial = false

    @Synchronized
    fun resetSession() {
        downloadClickCount = 0
        sessionRewardedAdsShown = 0
        sessionInterstitialsShown = 0
        lastInterstitialTimeMs = 0L
        transitionActionCount = 0
        cachedRewardedAd = null
        cachedInterstitialAd = null
        isPreloadingRewarded = false
        isPreloadingInterstitial = false
    }

    // ==========================================
    // REWARDED ADS
    // ==========================================
    @Synchronized
    fun preloadRewardedAd(context: Context) {
        if (cachedRewardedAd?.get() != null || isPreloadingRewarded || sessionRewardedAdsShown >= MAX_REWARDED_ADS_PER_SESSION) {
            return
        }
        val appContext = context.applicationContext
        isPreloadingRewarded = true
        val adUnitId = appContext.getString(R.string.admob_rewarded_ad_unit_id)

        RewardedAd.load(
            appContext,
            adUnitId,
            AdRequest.Builder().build(),
            object : RewardedAdLoadCallback() {
                override fun onAdLoaded(ad: RewardedAd) {
                    cachedRewardedAd = java.lang.ref.WeakReference(ad)
                    isPreloadingRewarded = false
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    cachedRewardedAd = null
                    isPreloadingRewarded = false
                }
            },
        )
    }

    @Synchronized
    fun checkAndShowRewardedAd(context: Context, onAdFinished: () -> Unit) {
        downloadClickCount++
        val isAdTurn = (sessionRewardedAdsShown < MAX_REWARDED_ADS_PER_SESSION) && (downloadClickCount % 3 == 0)

        if (!isAdTurn) {
            onAdFinished()
            return
        }

        val activity = context as? Activity
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            onAdFinished()
            return
        }

        var hasTriggered = false
        fun triggerOnce() {
            if (!hasTriggered) {
                hasTriggered = true
                onAdFinished()
            }
        }

        val handler = Handler(Looper.getMainLooper())
        val timeoutRunnable = Runnable { triggerOnce() }
        handler.postDelayed(timeoutRunnable, 2800L)

        val preloaded = cachedRewardedAd?.get()
        if (preloaded != null) {
            cachedRewardedAd = null
            preloaded.fullScreenContentCallback = object : FullScreenContentCallback() {
                override fun onAdDismissedFullScreenContent() {
                    handler.removeCallbacks(timeoutRunnable)
                    preloaded.fullScreenContentCallback = null
                    sessionRewardedAdsShown++
                    preloadRewardedAd(context)
                    triggerOnce()
                }

                override fun onAdFailedToShowFullScreenContent(error: com.google.android.gms.ads.AdError) {
                    handler.removeCallbacks(timeoutRunnable)
                    preloaded.fullScreenContentCallback = null
                    preloadRewardedAd(context)
                    triggerOnce()
                }
            }
            preloaded.show(activity) { _ -> }
            return
        }

        val adUnitId = context.getString(R.string.admob_rewarded_ad_unit_id)
        RewardedAd.load(
            activity.applicationContext,
            adUnitId,
            AdRequest.Builder().build(),
            object : RewardedAdLoadCallback() {
                override fun onAdLoaded(ad: RewardedAd) {
                    handler.removeCallbacks(timeoutRunnable)
                    if (activity.isFinishing || activity.isDestroyed) {
                        triggerOnce()
                        return
                    }
                    ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                        override fun onAdDismissedFullScreenContent() {
                            ad.fullScreenContentCallback = null
                            sessionRewardedAdsShown++
                            preloadRewardedAd(context)
                            triggerOnce()
                        }

                        override fun onAdFailedToShowFullScreenContent(error: com.google.android.gms.ads.AdError) {
                            ad.fullScreenContentCallback = null
                            preloadRewardedAd(context)
                            triggerOnce()
                        }
                    }
                    ad.show(activity) { _ -> }
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    handler.removeCallbacks(timeoutRunnable)
                    triggerOnce()
                }
            },
        )
    }

    // ==========================================
    // INTERSTITIAL ADS
    // ==========================================
    @Synchronized
    fun preloadInterstitialAd(context: Context) {
        if (cachedInterstitialAd?.get() != null || isPreloadingInterstitial || sessionInterstitialsShown >= MAX_INTERSTITIALS_PER_SESSION) {
            return
        }
        val appContext = context.applicationContext
        isPreloadingInterstitial = true
        val adUnitId = appContext.getString(R.string.admob_home_banner_unit_id)

        InterstitialAd.load(
            appContext,
            adUnitId,
            AdRequest.Builder().build(),
            object : InterstitialAdLoadCallback() {
                override fun onAdLoaded(ad: InterstitialAd) {
                    cachedInterstitialAd = java.lang.ref.WeakReference(ad)
                    isPreloadingInterstitial = false
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    cachedInterstitialAd = null
                    isPreloadingInterstitial = false
                }
            },
        )
    }

    @Synchronized
    fun checkAndShowInterstitialAd(context: Context, onFinished: () -> Unit) {
        transitionActionCount++
        val now = System.currentTimeMillis()

        val isEligible = sessionInterstitialsShown < MAX_INTERSTITIALS_PER_SESSION &&
            (now - lastInterstitialTimeMs >= MIN_INTERSTITIAL_GAP_MS) &&
            transitionActionCount >= 2

        if (!isEligible) {
            onFinished()
            return
        }

        val activity = context as? Activity
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            onFinished()
            return
        }

        val ad = cachedInterstitialAd?.get()
        if (ad == null) {
            onFinished()
            preloadInterstitialAd(context)
            return
        }

        cachedInterstitialAd = null
        var hasTriggered = false
        fun triggerOnce() {
            if (!hasTriggered) {
                hasTriggered = true
                onFinished()
            }
        }

        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                ad.fullScreenContentCallback = null
                sessionInterstitialsShown++
                lastInterstitialTimeMs = System.currentTimeMillis()
                preloadInterstitialAd(context)
                triggerOnce()
            }

            override fun onAdFailedToShowFullScreenContent(error: com.google.android.gms.ads.AdError) {
                ad.fullScreenContentCallback = null
                preloadInterstitialAd(context)
                triggerOnce()
            }
        }

        ad.show(activity)
    }
}
